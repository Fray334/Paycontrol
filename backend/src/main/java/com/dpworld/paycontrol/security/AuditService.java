package com.dpworld.paycontrol.security;

import com.dpworld.paycontrol.domain.AuditLog;
import com.dpworld.paycontrol.repo.AuditLogRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Escribe la pista de auditoria.
 *
 * <p>Cada registro se persiste en su propia transaccion: si la operacion de negocio termina
 * revirtiendose, el rastro del intento debe sobrevivir. Un fallo al auditar jamas propaga
 * hacia el flujo principal.
 */
@Service
public class AuditService {

    private static final Logger log = LoggerFactory.getLogger(AuditService.class);

    private final AuditLogRepository repository;
    private final ObjectMapper objectMapper;

    public AuditService(AuditLogRepository repository, ObjectMapper objectMapper) {
        this.repository = repository;
        this.objectMapper = objectMapper;
    }

    public void authFailure(String ip, String motivo, String contexto) {
        registrar(null, ip, "AUTENTICACION", null, AuditLog.DENEGADO,
                Map.of("motivo", motivo, "contexto", contexto == null ? "" : contexto));
    }

    public void ok(String actorEmail, String accion, String recurso, Map<String, ?> detalle) {
        registrar(actorEmail, null, accion, recurso, AuditLog.OK, detalle);
    }

    public void denegado(String actorEmail, String accion, String recurso, Map<String, ?> detalle) {
        registrar(actorEmail, null, accion, recurso, AuditLog.DENEGADO, detalle);
    }

    public void error(String actorEmail, String accion, String recurso, Map<String, ?> detalle) {
        registrar(actorEmail, null, accion, recurso, AuditLog.ERROR, detalle);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void registrar(String actorEmail, String ip, String accion, String recurso,
                          String resultado, Map<String, ?> detalle) {
        try {
            AuditLog entry = new AuditLog();
            entry.setActorEmail(actorEmail);
            entry.setIp(ip != null ? ip : MDC.get("clientIp"));
            entry.setAccion(accion);
            entry.setRecurso(recurso);
            entry.setResultado(resultado);
            entry.setUserAgent(MDC.get("userAgent"));
            entry.setRequestId(MDC.get("requestId"));
            entry.setDetalle(serializar(detalle));
            repository.save(entry);
        } catch (Exception e) {
            // La auditoria no puede tumbar la operacion; se degrada al log de aplicacion.
            log.warn("No se pudo persistir el registro de auditoria [{}]: {}", accion, e.getMessage());
        }
    }

    private String serializar(Map<String, ?> detalle) {
        if (detalle == null || detalle.isEmpty()) {
            return null;
        }
        try {
            Map<String, Object> limpio = new LinkedHashMap<>();
            detalle.forEach((k, v) -> {
                if (esSensible(k)) {
                    limpio.put(k, "[redactado]");
                } else if (v instanceof String s && s.length() > 500) {
                    limpio.put(k, s.substring(0, 500) + "...");
                } else {
                    limpio.put(k, v);
                }
            });
            return objectMapper.writeValueAsString(limpio);
        } catch (Exception e) {
            return null;
        }
    }

    /** Ninguna credencial ni contenido de archivo debe acabar en la tabla de auditoria. */
    private static boolean esSensible(String clave) {
        String k = clave.toLowerCase(java.util.Locale.ROOT);
        return k.contains("token") || k.contains("secret") || k.contains("password")
                || k.contains("apikey") || k.contains("api_key") || k.contains("contentbytes")
                || k.contains("authorization");
    }
}
