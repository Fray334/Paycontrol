package com.dpworld.paycontrol.repo;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Acceso de solo lectura a los catalogos y reglas de negocio.
 *
 * <p>Son datos de referencia, muy leidos y poco escritos, sin ciclo de vida ni relaciones
 * navegables. Consultarlos con SQL directo resulta mas claro y barato que mapearlos a
 * entidades JPA.
 */
@Repository
public class CatalogoRepository {

    private final JdbcClient jdbc;

    public CatalogoRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    // ---------------------------------------------------------------------------------
    // Proyecciones
    // ---------------------------------------------------------------------------------

    public record Beneficiario(Long id, String titulo, String ruc, String cuentaBancaria, String moneda) {
        /** Reproduce la regla de la Power App: sin cuenta registrada, el pago va "Según Oracle". */
        public String cuentaOEtiquetaPorDefecto() {
            return (cuentaBancaria == null || cuentaBancaria.isBlank()) ? "Según Oracle" : cuentaBancaria;
        }

        public boolean tieneCuentaRegistrada() {
            return cuentaBancaria != null && !cuentaBancaria.isBlank();
        }
    }

    public record Ejecutivo(Long id, String nombre, String email, String areaClave) {
    }

    public record AreaGeneral(String clave, String etiqueta, boolean requiereSubarea, String formulario) {
    }

    public record Area(Long id, String areaGeneralClave, String etiqueta, String claveAprobacion) {
    }

    public record Concepto(Long id, String areaGeneralClave, String etiqueta, String iniciales,
                           boolean permiteTextoLibre) {
    }

    public record ValorCatalogo(String tipo, String valor) {
    }

    // ---------------------------------------------------------------------------------
    // Consultas
    // ---------------------------------------------------------------------------------

    public List<AreaGeneral> areasGenerales() {
        return jdbc.sql("""
                        SELECT clave, etiqueta, requiere_subarea, formulario
                        FROM area_general WHERE activo ORDER BY orden
                        """)
                .query((rs, n) -> new AreaGeneral(
                        rs.getString("clave"), rs.getString("etiqueta"),
                        rs.getBoolean("requiere_subarea"), rs.getString("formulario")))
                .list();
    }

    public Optional<AreaGeneral> areaGeneral(String clave) {
        return jdbc.sql("""
                        SELECT clave, etiqueta, requiere_subarea, formulario
                        FROM area_general WHERE clave = :clave AND activo
                        """)
                .param("clave", clave)
                .query((rs, n) -> new AreaGeneral(
                        rs.getString("clave"), rs.getString("etiqueta"),
                        rs.getBoolean("requiere_subarea"), rs.getString("formulario")))
                .optional();
    }

    public List<Area> areasDe(String areaGeneralClave) {
        return jdbc.sql("""
                        SELECT id, area_general_clave, etiqueta, clave_aprobacion
                        FROM area WHERE area_general_clave = :clave AND activo ORDER BY orden
                        """)
                .param("clave", areaGeneralClave)
                .query((rs, n) -> new Area(rs.getLong("id"), rs.getString("area_general_clave"),
                        rs.getString("etiqueta"), rs.getString("clave_aprobacion")))
                .list();
    }

    public Optional<Area> area(String areaGeneralClave, String etiqueta) {
        return jdbc.sql("""
                        SELECT id, area_general_clave, etiqueta, clave_aprobacion
                        FROM area
                        WHERE area_general_clave = :clave AND LOWER(etiqueta) = LOWER(:etiqueta) AND activo
                        """)
                .param("clave", areaGeneralClave)
                .param("etiqueta", etiqueta)
                .query((rs, n) -> new Area(rs.getLong("id"), rs.getString("area_general_clave"),
                        rs.getString("etiqueta"), rs.getString("clave_aprobacion")))
                .optional();
    }

    public List<Concepto> conceptosDe(String areaGeneralClave) {
        return jdbc.sql("""
                        SELECT id, area_general_clave, etiqueta, iniciales, permite_texto_libre
                        FROM concepto WHERE area_general_clave = :clave AND activo ORDER BY orden
                        """)
                .param("clave", areaGeneralClave)
                .query((rs, n) -> new Concepto(rs.getLong("id"), rs.getString("area_general_clave"),
                        rs.getString("etiqueta"), rs.getString("iniciales"),
                        rs.getBoolean("permite_texto_libre")))
                .list();
    }

    public Optional<Concepto> concepto(String areaGeneralClave, String etiqueta) {
        return jdbc.sql("""
                        SELECT id, area_general_clave, etiqueta, iniciales, permite_texto_libre
                        FROM concepto
                        WHERE area_general_clave = :clave AND LOWER(etiqueta) = LOWER(:etiqueta) AND activo
                        """)
                .param("clave", areaGeneralClave)
                .param("etiqueta", etiqueta)
                .query((rs, n) -> new Concepto(rs.getLong("id"), rs.getString("area_general_clave"),
                        rs.getString("etiqueta"), rs.getString("iniciales"),
                        rs.getBoolean("permite_texto_libre")))
                .optional();
    }

    public Optional<String> inicialesDeConcepto(String concepto) {
        return jdbc.sql("SELECT iniciales FROM concepto_inicial WHERE concepto = LOWER(TRIM(:c))")
                .param("c", concepto)
                .query(String.class)
                .optional();
    }

    /** Resultado de busqueda con el total, para que la interfaz sepa cuanto queda fuera. */
    public record Resultado<T>(List<T> items, long total, boolean parcial) {
        public static <T> Resultado<T> de(List<T> items, long total) {
            return new Resultado<>(items, total, items.size() < total);
        }
    }

    public long contarBeneficiarios(String filtro) {
        return jdbc.sql("""
                        SELECT COUNT(*) FROM beneficiario
                        WHERE activo AND (:filtro = '' OR LOWER(titulo) LIKE '%' || LOWER(:filtro) || '%'
                                          OR ruc LIKE '%' || :filtro || '%')
                        """)
                .param("filtro", filtro == null ? "" : filtro.trim())
                .query(Long.class)
                .single();
    }

    public long contarValores(String tipo, String filtro) {
        return jdbc.sql("""
                        SELECT COUNT(*) FROM catalogo_valor
                        WHERE activo AND tipo = :tipo
                          AND (:filtro = '' OR LOWER(valor) LIKE '%' || LOWER(:filtro) || '%')
                        """)
                .param("tipo", tipo)
                .param("filtro", filtro == null ? "" : filtro.trim())
                .query(Long.class)
                .single();
    }

    public List<Beneficiario> beneficiarios(String filtro, int limite) {
        String sql = """
                SELECT id, titulo, ruc, cuenta_bancaria, moneda FROM beneficiario
                WHERE activo AND (:filtro = '' OR LOWER(titulo) LIKE '%' || LOWER(:filtro) || '%'
                                  OR ruc LIKE '%' || :filtro || '%')
                ORDER BY titulo LIMIT :limite
                """;
        return jdbc.sql(sql)
                .param("filtro", filtro == null ? "" : filtro.trim())
                .param("limite", limite)
                .query((rs, n) -> new Beneficiario(rs.getLong("id"), rs.getString("titulo"),
                        rs.getString("ruc"), rs.getString("cuenta_bancaria"), rs.getString("moneda")))
                .list();
    }

    public Optional<Beneficiario> beneficiarioPorTitulo(String titulo) {
        return jdbc.sql("""
                        SELECT id, titulo, ruc, cuenta_bancaria, moneda FROM beneficiario
                        WHERE activo AND LOWER(TRIM(titulo)) = LOWER(TRIM(:titulo))
                        """)
                .param("titulo", titulo)
                .query((rs, n) -> new Beneficiario(rs.getLong("id"), rs.getString("titulo"),
                        rs.getString("ruc"), rs.getString("cuenta_bancaria"), rs.getString("moneda")))
                .optional();
    }

    public List<Ejecutivo> ejecutivosDe(String areaClave) {
        return jdbc.sql("""
                        SELECT id, nombre, email, area_clave FROM ejecutivo
                        WHERE activo AND area_clave = :area ORDER BY nombre
                        """)
                .param("area", areaClave)
                .query((rs, n) -> new Ejecutivo(rs.getLong("id"), rs.getString("nombre"),
                        rs.getString("email"), rs.getString("area_clave")))
                .list();
    }

    /**
     * Resuelve el ejecutivo aprobador del solicitante. Reproduce el Filter_array del flujo
     * 'Actualizar_aprobadores': primero por nombre, despues acotando por area.
     */
    /**
     * Claves de aprobacion distintas. Varias subareas comparten cadena de aprobacion, asi que
     * esta lista es mas corta que la de areas y es la unidad con la que se configuran los
     * aprobadores.
     */
    public List<String> clavesDeAprobacion() {
        return jdbc.sql("""
                        SELECT DISTINCT clave_aprobacion FROM area
                        WHERE activo AND clave_aprobacion IS NOT NULL
                        ORDER BY clave_aprobacion
                        """)
                .query(String.class)
                .list();
    }

    public Optional<Ejecutivo> ejecutivoPorNombreYArea(String nombre, String areaClave) {
        return jdbc.sql("""
                        SELECT id, nombre, email, area_clave FROM ejecutivo
                        WHERE activo AND LOWER(TRIM(nombre)) = LOWER(TRIM(:nombre)) AND area_clave = :area
                        LIMIT 1
                        """)
                .param("nombre", nombre)
                .param("area", areaClave)
                .query((rs, n) -> new Ejecutivo(rs.getLong("id"), rs.getString("nombre"),
                        rs.getString("email"), rs.getString("area_clave")))
                .optional();
    }

    public Optional<Ejecutivo> ejecutivoPorEmail(String email) {
        return jdbc.sql("""
                        SELECT id, nombre, email, area_clave FROM ejecutivo
                        WHERE activo AND LOWER(email) = LOWER(:email) LIMIT 1
                        """)
                .param("email", email)
                .query((rs, n) -> new Ejecutivo(rs.getLong("id"), rs.getString("nombre"),
                        rs.getString("email"), rs.getString("area_clave")))
                .optional();
    }

    /** Aprobadores fijos del area, filtrados por el tramo de importe aplicable. */
    public List<String> aprobadoresDe(String areaClave, BigDecimal importe) {
        return jdbc.sql("""
                        SELECT email FROM aprobador_regla
                        WHERE activo AND area_clave = :area
                          AND :importe >= importe_min
                          AND (importe_max IS NULL OR :importe < importe_max)
                        ORDER BY orden
                        """)
                .param("area", areaClave)
                .param("importe", importe)
                .query(String.class)
                .list();
    }

    public List<String> valoresDe(String tipo, String filtro, int limite) {
        return jdbc.sql("""
                        SELECT valor FROM catalogo_valor
                        WHERE activo AND tipo = :tipo
                          AND (:filtro = '' OR LOWER(valor) LIKE '%' || LOWER(:filtro) || '%')
                        ORDER BY valor LIMIT :limite
                        """)
                .param("tipo", tipo)
                .param("filtro", filtro == null ? "" : filtro.trim())
                .param("limite", limite)
                .query(String.class)
                .list();
    }

    public boolean existeValor(String tipo, String valor) {
        Integer n = jdbc.sql("""
                        SELECT 1 FROM catalogo_valor
                        WHERE activo AND tipo = :tipo AND LOWER(TRIM(valor)) = LOWER(TRIM(:valor)) LIMIT 1
                        """)
                .param("tipo", tipo)
                .param("valor", valor)
                .query(Integer.class)
                .optional()
                .orElse(null);
        return n != null;
    }
}
