package com.dpworld.paycontrol.web;

import com.dpworld.paycontrol.security.AuditService;
import com.dpworld.paycontrol.security.AuthenticatedUser;
import com.dpworld.paycontrol.security.ClientIp;
import com.dpworld.paycontrol.security.RateLimiter;
import com.dpworld.paycontrol.security.TurnstileVerifier;
import com.dpworld.paycontrol.service.AccesoService;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/**
 * Autorregistro y lista de acceso (F6). Ver docs/specs/acceso-lista-blanca.md.
 *
 * <p>La ruta publica pide el enlace para definir la contrasena y responde siempre lo mismo. Las de
 * administracion quedan bajo {@code /api/v1/admin}, que {@code SecurityConfig} reserva al rol ADMIN.
 */
@RestController
public class AccesoController {

    static final String MENSAJE_NEUTRO = "Si su correo está autorizado, en unos minutos recibirá un enlace para "
            + "crear o cambiar su contraseña. Revise también la carpeta de correo no deseado.";

    /** Por IP, aparte del limite general: pedir enlaces es lo unico que se hace sin sesion. */
    private static final int ENLACES_POR_MINUTO_POR_IP = 5;

    private final AccesoService acceso;
    private final TurnstileVerifier turnstile;
    private final RateLimiter limiter;
    private final AuditService audit;

    public AccesoController(AccesoService acceso, TurnstileVerifier turnstile, RateLimiter limiter, AuditService audit) {
        this.acceso = acceso;
        this.turnstile = turnstile;
        this.limiter = limiter;
        this.audit = audit;
    }

    public record PedirEnlace(String email) {
    }

    @PostMapping("/api/v1/publico/acceso/enlace")
    public ResponseEntity<Map<String, Object>> pedirEnlace(@RequestBody PedirEnlace cuerpo,
                                                           @RequestHeader(value = "X-Turnstile-Token", required = false) String token,
                                                           HttpServletRequest request) {
        String ip = ClientIp.of(request);
        turnstile.exigir(token, ip);
        if (!limiter.permitir("enlace-acceso:" + ip, ENLACES_POR_MINUTO_POR_IP)) {
            audit.registrar(null, ip, "ACCESO_ENLACE", null, "DENEGADO", Map.of("motivo", "límite por IP"));
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                    .body(Map.of("mensaje", "Demasiadas solicitudes. Espere un minuto e inténtelo de nuevo."));
        }
        acceso.solicitarEnlace(cuerpo == null ? null : cuerpo.email(), ip);
        return ResponseEntity.accepted().body(Map.of("mensaje", MENSAJE_NEUTRO));
    }

    // ---------------------------------------------------------------------------------
    // Administracion → Accesos
    // ---------------------------------------------------------------------------------

    @GetMapping("/api/v1/admin/accesos")
    public AccesoService.Panel panel() {
        return acceso.panel();
    }

    public record Autorizar(String email, String tipo, String organizacion, String nota, boolean enviarEnlace) {
    }

    @PostMapping("/api/v1/admin/accesos")
    public Map<String, Object> autorizar(@RequestBody Autorizar cuerpo, @AuthenticationPrincipal AuthenticatedUser usuario) {
        acceso.autorizar(cuerpo.email(), cuerpo.tipo(), cuerpo.organizacion(), cuerpo.nota(), usuario.email());
        boolean enviado = false;
        if (cuerpo.enviarEnlace()) {
            acceso.enviarEnlaceDesdePanel(cuerpo.email(), usuario.email());
            enviado = true;
        }
        return Map.of("autorizado", true, "enlaceEnviado", enviado);
    }

    public record PorCorreo(String email, String motivo) {
    }

    @PostMapping("/api/v1/admin/accesos/desactivar")
    public Map<String, Object> desactivar(@RequestBody PorCorreo cuerpo, @AuthenticationPrincipal AuthenticatedUser usuario) {
        acceso.desactivar(cuerpo.email(), cuerpo.motivo(), usuario.email());
        return Map.of("desactivado", true);
    }

    @PostMapping("/api/v1/admin/accesos/reactivar")
    public Map<String, Object> reactivar(@RequestBody PorCorreo cuerpo, @AuthenticationPrincipal AuthenticatedUser usuario) {
        acceso.reactivar(cuerpo.email(), usuario.email());
        return Map.of("reactivado", true);
    }

    @PostMapping("/api/v1/admin/accesos/enlace")
    public Map<String, Object> enviarEnlace(@RequestBody PorCorreo cuerpo, @AuthenticationPrincipal AuthenticatedUser usuario) {
        acceso.enviarEnlaceDesdePanel(cuerpo.email(), usuario.email());
        return Map.of("enviado", true);
    }

    @PostMapping("/api/v1/admin/accesos/segundo-factor")
    public Map<String, Object> restablecerSegundoFactor(@RequestBody PorCorreo cuerpo,
                                                        @AuthenticationPrincipal AuthenticatedUser usuario) {
        acceso.restablecerSegundoFactor(cuerpo.email(), usuario.email());
        return Map.of("restablecido", true);
    }
}
