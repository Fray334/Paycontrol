package com.dpworld.paycontrol.security;

import com.dpworld.paycontrol.config.PaycontrolProperties;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * Sesiones que pasaron Turnstile al entrar. Ver docs/specs/captcha-acceso.md.
 *
 * <p>El acceso va del navegador a Firebase sin pasar por este servidor: un captcha solo en la
 * pantalla no frena a un bot que llame a Firebase directamente. Lo que se hace es no servir datos a
 * una sesion que no lo paso. La sesion se identifica por usuario e instante del inicio de sesion
 * ({@code auth_time}), que no cambia al renovar el token cada hora: se verifica una vez por acceso.
 *
 * <p>Se consulta en cada peticion, asi que lo verificado se guarda tambien en memoria.
 */
@Service
public class SesionVerificadaService {

    private static final Logger log = LoggerFactory.getLogger(SesionVerificadaService.class);

    private final JdbcClient jdbc;
    private final PaycontrolProperties props;
    private final TurnstileVerifier turnstile;
    private final AuditService audit;
    private final Set<String> enMemoria = ConcurrentHashMap.newKeySet();

    public SesionVerificadaService(JdbcClient jdbc, PaycontrolProperties props, TurnstileVerifier turnstile,
                                   AuditService audit) {
        this.jdbc = jdbc;
        this.props = props;
        this.turnstile = turnstile;
        this.audit = audit;
    }

    /** Si hay que exigirla: solo con Turnstile encendido y un proveedor que diga cuando se entro. */
    public boolean exigible(Long authTime) {
        return props.turnstile() != null && props.turnstile().enabled() && authTime != null;
    }

    public boolean verificada(String uid, Long authTime) {
        if (!exigible(authTime)) {
            return true;
        }
        String clave = uid + "@" + authTime;
        if (enMemoria.contains(clave)) {
            return true;
        }
        boolean enBase = jdbc.sql("SELECT EXISTS (SELECT 1 FROM sesion_verificada WHERE uid = :u AND auth_time = :t)")
                .param("u", uid).param("t", authTime)
                .query(Boolean.class).single();
        if (enBase) {
            enMemoria.add(clave);
        }
        return enBase;
    }

    /**
     * Valida el token de Turnstile con Cloudflare y anota la sesion.
     *
     * @throws TurnstileVerifier.CaptchaInvalidoException si Cloudflare no lo da por bueno
     */
    public void verificar(AuthenticatedUser usuario, Long authTime, String token, String ip) {
        if (!exigible(authTime)) {
            return;
        }
        try {
            turnstile.exigir(token, ip);
        } catch (TurnstileVerifier.CaptchaInvalidoException e) {
            audit.denegado(usuario.email(), "SESION_VERIFICAR", null, Map.of("ip", ip == null ? "" : ip));
            throw e;
        }
        jdbc.sql("""
                    INSERT INTO sesion_verificada (uid, auth_time, email, ip) VALUES (:u, :t, :e, :ip)
                    ON CONFLICT (uid, auth_time) DO NOTHING
                    """)
                .param("u", usuario.subject()).param("t", authTime).param("e", usuario.email()).param("ip", ip)
                .update();
        enMemoria.add(usuario.subject() + "@" + authTime);
        audit.ok(usuario.email(), "SESION_VERIFICAR", null, Map.of("ip", ip == null ? "" : ip));
    }

    @Scheduled(cron = "0 15 4 * * *", zone = "America/Lima")
    public void limpiar() {
        int n = jdbc.sql("DELETE FROM sesion_verificada WHERE verificada_en < NOW() - INTERVAL '90 days'").update();
        if (n > 0) {
            enMemoria.clear();
            log.info("Sesiones verificadas antiguas borradas: {}", n);
        }
    }
}
