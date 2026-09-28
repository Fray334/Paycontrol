package com.dpworld.paycontrol.web;

import com.dpworld.paycontrol.config.PaycontrolProperties;
import com.dpworld.paycontrol.domain.FacturaExtraida;
import com.dpworld.paycontrol.security.AuthenticatedUser;
import com.dpworld.paycontrol.security.ClientIp;
import com.dpworld.paycontrol.security.RateLimiter;
import com.dpworld.paycontrol.security.TurnstileVerifier;
import com.dpworld.paycontrol.service.FacturaService;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * Rendicion de facturas.
 *
 * <p>El flujo tiene dos pasos por diseno: {@code POST .../facturas} analiza y concilia, y
 * devuelve {@code requiereConfirmacion} cuando encuentra diferencias; la interfaz muestra
 * entonces las discrepancias y, si el usuario acepta, llama a {@code .../confirmar}. Cuando
 * todo cuadra el primer paso ya deja el envio completado y no hace falta el segundo.
 */
@RestController
@RequestMapping("/api/v1/anticipos/{anticipoId}/facturas")
public class FacturaController {

    private final FacturaService facturas;
    private final TurnstileVerifier turnstile;
    private final RateLimiter rateLimiter;
    private final PaycontrolProperties props;

    public FacturaController(FacturaService facturas,
                             TurnstileVerifier turnstile,
                             RateLimiter rateLimiter,
                             PaycontrolProperties props) {
        this.facturas = facturas;
        this.turnstile = turnstile;
        this.rateLimiter = rateLimiter;
        this.props = props;
    }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<FacturaService.Analisis> subir(
            @PathVariable long anticipoId,
            @RequestParam("archivos") List<MultipartFile> archivos,
            @RequestParam(value = "comentario", required = false) String comentario,
            @RequestHeader(value = "X-Turnstile-Token", required = false) String turnstileToken,
            @AuthenticationPrincipal AuthenticatedUser usuario,
            HttpServletRequest request) {

        if (!rateLimiter.permitir("factura:" + usuario.email(),
                props.rateLimit().writesPerMinutePerUser())) {
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS).build();
        }
        turnstile.exigir(turnstileToken, ClientIp.of(request));

        return ResponseEntity.ok(facturas.analizar(anticipoId, archivos, comentario, usuario));
    }

    /** Confirma el envio pese a las diferencias detectadas. */
    /** Rendir en parte: lo facturado queda en el anticipo y el resto pasa a un saldo nuevo (fase 6). */
    @PostMapping("/{envioId}/confirmar-parcial")
    public FacturaService.Analisis confirmarParcial(@PathVariable long anticipoId, @PathVariable long envioId,
                                                    @AuthenticationPrincipal AuthenticatedUser usuario) {
        return facturas.confirmarParcial(envioId, usuario);
    }

    @PostMapping("/{envioId}/confirmar")
    public FacturaService.Analisis confirmar(@PathVariable long anticipoId,
                                             @PathVariable long envioId,
                                             @AuthenticationPrincipal AuthenticatedUser usuario) {
        return facturas.confirmar(envioId, usuario);
    }

    /** Descarta un analisis pendiente y libera los archivos en espera. */
    @DeleteMapping("/{envioId}")
    public ResponseEntity<Void> cancelar(@PathVariable long anticipoId,
                                         @PathVariable long envioId,
                                         @AuthenticationPrincipal AuthenticatedUser usuario) {
        facturas.cancelar(envioId, usuario);
        return ResponseEntity.noContent().build();
    }

    /** Historial de lecturas realizadas sobre el anticipo. */
    @GetMapping
    public List<FacturaExtraida> extraidas(@PathVariable long anticipoId,
                                           @AuthenticationPrincipal AuthenticatedUser usuario) {
        return facturas.facturasDe(anticipoId, usuario);
    }
}
