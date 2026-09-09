package com.dpworld.paycontrol.repo;

import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/**
 * Archivos de factura en espera de confirmacion.
 *
 * <p>Se accede con SQL directo porque el contenido es un BYTEA que puede rondar los 15 MB:
 * mapearlo a una entidad JPA implicaria que el contexto de persistencia lo mantenga en
 * memoria durante toda la transaccion sin ninguna ventaja a cambio.
 */
@Repository
public class FacturaStagingRepository {

    private final JdbcClient jdbc;

    public FacturaStagingRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public record ArchivoEnEspera(Long id, String nombre, String contentType, int tamano, byte[] contenido) {
    }

    @Transactional
    public void guardar(long envioId, String nombre, String contentType, byte[] contenido) {
        jdbc.sql("""
                        INSERT INTO factura_staging (envio_id, nombre, content_type, tamano, contenido)
                        VALUES (:envioId, :nombre, :contentType, :tamano, :contenido)
                        """)
                .param("envioId", envioId)
                .param("nombre", nombre)
                .param("contentType", contentType)
                .param("tamano", contenido.length)
                .param("contenido", contenido)
                .update();
    }

    public List<ArchivoEnEspera> porEnvio(long envioId) {
        return jdbc.sql("""
                        SELECT id, nombre, content_type, tamano, contenido
                        FROM factura_staging WHERE envio_id = :envioId ORDER BY id
                        """)
                .param("envioId", envioId)
                .query((rs, n) -> new ArchivoEnEspera(
                        rs.getLong("id"),
                        rs.getString("nombre"),
                        rs.getString("content_type"),
                        rs.getInt("tamano"),
                        rs.getBytes("contenido")))
                .list();
    }

    @Transactional
    public int eliminarPorEnvio(long envioId) {
        return jdbc.sql("DELETE FROM factura_staging WHERE envio_id = :envioId")
                .param("envioId", envioId)
                .update();
    }

    /** Limpieza de envios abandonados: nadie confirmo y los archivos caducaron. */
    @Transactional
    public int eliminarCaducados() {
        return jdbc.sql("DELETE FROM factura_staging WHERE expira_en < NOW()").update();
    }
}
