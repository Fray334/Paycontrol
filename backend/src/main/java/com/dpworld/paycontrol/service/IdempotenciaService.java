package com.dpworld.paycontrol.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Optional;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * Registro de un anticipo a prueba de reintentos (tabla {@code idempotency_key}, creada en V1 y sin
 * uso hasta el despliegue del 28/09/2026).
 *
 * <p>Detras de Cloudflare, una peticion que pasa de 100 s se corta con un 524 aunque el servidor
 * siga trabajando y termine registrando el anticipo en SharePoint. Quien la envio ve un error y la
 * repite: sin esto, habria dos anticipos. El formulario manda la misma clave en cada reintento; si
 * ya se completo, se devuelve aquel resultado y no se crea nada.
 */
@Service
public class IdempotenciaService {

    private static final Logger log = LoggerFactory.getLogger(IdempotenciaService.class);
    private static final Pattern FORMATO = Pattern.compile("^[A-Za-z0-9-]{16,100}$");

    private final JdbcClient jdbc;
    private final ObjectMapper json;

    public IdempotenciaService(JdbcClient jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    /** Lo que decide la reserva: seguir con el registro o devolver el que ya se hizo. */
    public record Reserva(boolean seguir, String respuestaPrevia) {
    }

    /**
     * Reserva la clave para este usuario y ruta. Sin clave (o con una que no tiene formato) se sigue
     * como antes: la idempotencia es una proteccion, no un requisito.
     */
    public Reserva reservar(String clave, String email, String ruta) {
        if (clave == null || !FORMATO.matcher(clave).matches()) {
            return new Reserva(true, null);
        }
        int nuevas = jdbc.sql("""
                    INSERT INTO idempotency_key (clave, email_usuario, endpoint) VALUES (:c, :e, :r)
                    ON CONFLICT (clave) DO NOTHING
                    """)
                .param("c", clave).param("e", email).param("r", ruta)
                .update();
        if (nuevas == 1) {
            return new Reserva(true, null);
        }
        record Fila(String email, String ruta, String estado, String respuesta) {
        }
        Fila f = jdbc.sql("SELECT email_usuario, endpoint, estado, respuesta::text AS respuesta FROM idempotency_key WHERE clave = :c")
                .param("c", clave)
                .query((rs, n) -> new Fila(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4)))
                .single();
        // Una clave ajena (otro usuario u otra ruta) no puede servir para leer una respuesta que no es suya.
        if (!f.email().equalsIgnoreCase(email) || !f.ruta().equals(ruta)) {
            throw new ReglaNegocioException("La solicitud no se pudo identificar. Recargue la página e inténtelo de nuevo.");
        }
        return switch (f.estado()) {
            case "COMPLETADO" -> {
                log.info("Reintento de {} en {}: se devuelve el registro ya hecho", email, ruta);
                yield new Reserva(false, f.respuesta());
            }
            case "EN_PROCESO" -> throw new ReglaNegocioException(
                    "Esta solicitud ya se está registrando. Espere un momento y revise su historial antes de repetirla.");
            default -> {
                // FALLIDO: el intento anterior no registro nada; se puede volver a intentar.
                jdbc.sql("UPDATE idempotency_key SET estado = 'EN_PROCESO', respuesta = NULL WHERE clave = :c")
                        .param("c", clave).update();
                yield new Reserva(true, null);
            }
        };
    }

    public void completar(String clave, Object respuesta) {
        if (clave == null || !FORMATO.matcher(clave).matches()) {
            return;
        }
        try {
            jdbc.sql("UPDATE idempotency_key SET estado = 'COMPLETADO', respuesta = CAST(:j AS jsonb) WHERE clave = :c")
                    .param("j", json.writeValueAsString(respuesta)).param("c", clave).update();
        } catch (Exception e) {
            // Registrado ya esta; lo unico que se pierde es la proteccion ante un reintento.
            log.warn("No se pudo guardar la respuesta de la clave de idempotencia: {}", e.getMessage());
        }
    }

    /** El intento no creo nada (error o, en un directo, diferencias por confirmar): la clave se libera. */
    public void liberar(String clave) {
        if (clave == null || !FORMATO.matcher(clave).matches()) {
            return;
        }
        jdbc.sql("UPDATE idempotency_key SET estado = 'FALLIDO' WHERE clave = :c AND estado = 'EN_PROCESO'")
                .param("c", clave).update();
    }

    public <T> Optional<T> leer(String respuesta, Class<T> tipo) {
        try {
            return Optional.ofNullable(respuesta == null ? null : json.readValue(respuesta, tipo));
        } catch (Exception e) {
            return Optional.empty();
        }
    }
}
