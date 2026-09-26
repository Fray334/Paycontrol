package com.dpworld.paycontrol.web;

import com.dpworld.paycontrol.config.PaycontrolProperties;
import com.dpworld.paycontrol.security.AuditService;
import com.dpworld.paycontrol.security.AuthenticatedUser;
import com.dpworld.paycontrol.security.ClientIp;
import com.dpworld.paycontrol.security.RateLimiter;
import com.dpworld.paycontrol.security.TurnstileVerifier;
import com.dpworld.paycontrol.service.BloqueoService;
import com.dpworld.paycontrol.service.FacturaService;
import java.util.List;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.multipart.MultipartFile;
import com.dpworld.paycontrol.service.SolicitudService;
import com.dpworld.paycontrol.web.dto.SolicitudAnticipoRequest;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Alta de solicitudes de anticipo.
 *
 * <p>El cliente no conoce ninguna URL de Microsoft ni ningun token: envia el formulario a
 * este endpoint y el backend se encarga del resto. Es la respuesta directa al hallazgo 4 del
 * informe de seguridad ("exposicion de endpoint con firma en el HTML").
 */
@RestController
@RequestMapping("/api/v1/solicitudes")
public class SolicitudController {

    private final SolicitudService solicitudes;
    private final BloqueoService bloqueos;
    private final TurnstileVerifier turnstile;
    private final RateLimiter rateLimiter;
    private final PaycontrolProperties props;
    private final AuditService audit;

    public SolicitudController(SolicitudService solicitudes,
                               BloqueoService bloqueos,
                               TurnstileVerifier turnstile,
                               RateLimiter rateLimiter,
                               PaycontrolProperties props,
                               AuditService audit) {
        this.solicitudes = solicitudes;
        this.bloqueos = bloqueos;
        this.turnstile = turnstile;
        this.rateLimiter = rateLimiter;
        this.props = props;
        this.audit = audit;
    }

    public record RespuestaSolicitud(long id, String codigoAnticipo, String integral,
                                     String fecha, String mensaje, String avisoHorario) {
    }

    @PostMapping
    public ResponseEntity<RespuestaSolicitud> crear(
            @Valid @RequestBody SolicitudAnticipoRequest peticion,
            @RequestHeader(value = "X-Turnstile-Token", required = false) String turnstileToken,
            @AuthenticationPrincipal AuthenticatedUser usuario,
            HttpServletRequest request) {

        String ip = ClientIp.of(request);

        // Limite propio por usuario, mas estricto que el general por IP.
        if (!rateLimiter.permitir("solicitud:" + usuario.email(),
                props.rateLimit().solicitudesPerMinutePerUser())) {
            audit.denegado(usuario.email(), "SOLICITUD_RATE_LIMIT", null, Map.of("ip", ip));
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS).build();
        }

        turnstile.exigir(turnstileToken, ip);

        SolicitudService.Resultado resultado = solicitudes.registrar(peticion, usuario);

        return ResponseEntity.status(HttpStatus.CREATED).body(new RespuestaSolicitud(
                resultado.spId(),
                resultado.codigoAnticipo(),
                resultado.integral(),
                resultado.fecha().toString(),
                "Su solicitud se registró correctamente y se envió el correo de confirmación.",
                "Recuerde que las solicitudes registradas después del mediodía ("
                        + props.rules().horaCorte() + ") se procesan al día siguiente."));
    }

    /**
     * Respuesta de un anticipo directo: el anticipo creado, o solo lo leido en las facturas si hay
     * diferencias que el usuario todavia no ha confirmado.
     */
    public record RespuestaDirecto(RespuestaSolicitud solicitud, FacturaService.Analisis analisis,
                                   List<String> avisos) {
    }

    /**
     * Anticipo directo: el formulario y las facturas en la misma peticion (docs/specs/anticipo-directo.md).
     * Si la lectura no cuadra y {@code confirmado} es falso, no se crea nada y se devuelven las
     * diferencias; el formulario las ensena y vuelve a enviar con {@code confirmado=true}.
     */
    @PostMapping(value = "/directo", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<RespuestaDirecto> crearDirecto(
            @Valid @RequestPart("datos") SolicitudAnticipoRequest peticion,
            @RequestParam("archivos") List<MultipartFile> archivos,
            @RequestParam(value = "confirmado", defaultValue = "false") boolean confirmado,
            @RequestParam(value = "comentario", required = false) String comentario,
            @RequestHeader(value = "X-Turnstile-Token", required = false) String turnstileToken,
            @AuthenticationPrincipal AuthenticatedUser usuario,
            HttpServletRequest request) {

        String ip = ClientIp.of(request);
        if (!rateLimiter.permitir("solicitud:" + usuario.email(),
                props.rateLimit().solicitudesPerMinutePerUser())) {
            audit.denegado(usuario.email(), "SOLICITUD_RATE_LIMIT", null, Map.of("ip", ip));
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS).build();
        }
        turnstile.exigir(turnstileToken, ip);

        SolicitudService.ResultadoDirecto r = solicitudes.registrarDirecto(peticion, archivos, confirmado, comentario,
                usuario);
        if (r.resultado() == null) {
            return ResponseEntity.ok(new RespuestaDirecto(null, r.analisis(), r.avisos()));
        }
        SolicitudService.Resultado resultado = r.resultado();
        return ResponseEntity.status(HttpStatus.CREATED).body(new RespuestaDirecto(new RespuestaSolicitud(
                resultado.spId(),
                resultado.codigoAnticipo(),
                resultado.integral(),
                resultado.fecha().toString(),
                "Su anticipo directo se registró con las facturas adjuntas y se envió el correo de confirmación. "
                        + "Pasará a Costos cuando contabilidad genere el PDF.",
                "Recuerde que las solicitudes registradas después del mediodía ("
                        + props.rules().horaCorte() + ") se procesan al día siguiente."), r.analisis(), r.avisos()));
    }

    /**
     * Situacion de rendicion del usuario. El formulario la consulta al entrar para poder
     * avisar antes de que el usuario rellene todo y se encuentre con el bloqueo al enviar.
     */
    @GetMapping("/elegibilidad")
    public BloqueoService.Estado elegibilidad(@AuthenticationPrincipal AuthenticatedUser usuario) {
        // Sin parametros: el bloqueo depende solo de quien consulta. El ejecutivo que elija
        // despues en el formulario no lo altera, asi que este aviso ya es definitivo.
        return bloqueos.evaluar(usuario.email());
    }
}
