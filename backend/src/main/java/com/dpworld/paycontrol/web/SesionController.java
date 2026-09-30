package com.dpworld.paycontrol.web;

import com.dpworld.paycontrol.security.AuthTokenFilter;
import com.dpworld.paycontrol.security.AuthenticatedUser;
import com.dpworld.paycontrol.security.ClientIp;
import com.dpworld.paycontrol.security.RateLimiter;
import com.dpworld.paycontrol.security.SesionVerificadaService;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/** Verifica con Turnstile la sesion recien abierta (docs/specs/captcha-acceso.md). */
@RestController
public class SesionController {

    private static final int VERIFICACIONES_POR_MINUTO_POR_IP = 10;

    private final SesionVerificadaService sesiones;
    private final RateLimiter limiter;

    public SesionController(SesionVerificadaService sesiones, RateLimiter limiter) {
        this.sesiones = sesiones;
        this.limiter = limiter;
    }

    @PostMapping(AuthTokenFilter.RUTA_VERIFICAR)
    public ResponseEntity<Map<String, Object>> verificar(
            @RequestHeader(value = "X-Turnstile-Token", required = false) String token,
            @AuthenticationPrincipal AuthenticatedUser usuario,
            HttpServletRequest request) {
        String ip = ClientIp.of(request);
        if (!limiter.permitir("sesion-verificar:" + ip, VERIFICACIONES_POR_MINUTO_POR_IP)) {
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                    .body(Map.of("mensaje", "Demasiados intentos. Espere un minuto."));
        }
        Object authTime = request.getAttribute(AuthTokenFilter.ATRIBUTO_AUTH_TIME);
        sesiones.verificar(usuario, authTime instanceof Long t ? t : null, token, ip);
        return ResponseEntity.ok(Map.of("verificada", true));
    }
}
