package com.dpworld.paycontrol.service;

import com.dpworld.paycontrol.security.AuthenticatedUser;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * Consulta del historial de anticipos, con filtros y paginacion resueltos en base de datos.
 *
 * <p>La Power App tenia que mantener dos versiones de cada consulta y alternar entre ellas
 * segun se superase el limite de delegacion de 2 000 registros, con el resultado de que los
 * filtros se comportaban distinto para un usuario con mucho historial. Aqui el filtrado
 * ocurre siempre en Postgres, de modo que el comportamiento es uniforme.
 *
 * <p>El alcance no es un filtro mas: se aplica siempre en el servidor. Un usuario sin rol de
 * administrador solo puede ver lo suyo, aunque manipule los parametros de la peticion.
 */
@Service
public class HistorialService {

    /** Columnas por las que se admite ordenar. Lista blanca frente a inyeccion por ORDER BY. */
    private static final Map<String, String> ORDENABLES = Map.of(
            "fecha", "fecha",
            "importe", "importe",
            "id", "sp_id",
            "codigo", "codigo_anticipo",
            "estado", "estado",
            "razonSocial", "razon_social");

    private static final int TAMANO_MAXIMO = 100;

    private final JdbcClient jdbc;
    private final IdentidadService identidad;

    public HistorialService(JdbcClient jdbc, IdentidadService identidad) {
        this.jdbc = jdbc;
        this.identidad = identidad;
    }

    public record Filtros(String q, String razonSocial, String solicitante, String tipoOperacion,
                          String sede,
                          String areaGeneral, String area, String estado, String situacion,
                          Instant fechaDesde, Instant fechaHasta, String ordenarPor, String direccion,
                          Integer pagina, Integer tamano) {
    }

    public record Fila(Long id, String codigoAnticipo, Instant fecha, String solicitante,
                       String razonSocial, String rucBeneficiario, String moneda, BigDecimal importe,
                       String referenciaBl, String referenciaBk, String tipoOperacion, String concepto,
                       String cliente, String estado, String statusAprob, boolean facturaSubida,
                       String nFactura, String integral, String observaciones, String areaGeneral,
                       String area, String emailUsuario, int adjuntos, boolean puedeSubirFactura,
                       /*
                        * El estado interno del expediente, que SharePoint no sabe representar.
                        * `estado` dice "Enviado a costos" durante todo el recorrido; este
                        * distingue si esta en Mesa de Partes, en Contabilidad o devuelto.
                        */
                       String estadoExpediente,
                       String sede,
                       /*
                        * Donde esta en el camino aprobacion -> pago -> rendicion -> cierre, segun
                        * la vista v_situacion_anticipo. Es lo que decide si bloquea y si cuenta en
                        * el tablero, asi que la pantalla lo ensena tal cual.
                        */
                       String situacion,
                       boolean puedeConfirmarPago,
                       /* Administrador general o del area: puede anular y reasignar (fase 5). */
                       boolean puedeGestionar,
                       /* Segundos que quedan para deshacer su anulacion; 0 si no hay ninguna reciente. */
                       long segundosParaDeshacerAnulacion,
                       /* «Pago por anticipo» o «Anticipo directo»; vacio en los antiguos. */
                       String tipoAnticipo,
                       /* Directo, pendiente y con PDF: se puede enviar a Costos a mano. */
                       boolean puedeEnviarACostos,
                       /* Rendido parcial: «Saldo de X» o «Saldo en Y», con el importe original. */
                       String infoParticion,
                       /* Aprobado y con PDF: al rendir se ofrece partir si lo facturado es menor. */
                       boolean puedePartir,
                       /* Saldo abierto de una particion: se puede cerrar sin factura (Aplicado). */
                       boolean puedeCerrarSaldo,
                       /* Retirado de la lista de trabajo: vive en el historico (fase 7). */
                       boolean enHistorico) {
    }

    public record Pagina(List<Fila> filas, long total, int pagina, int tamano, boolean alcanceGlobal) {
    }

    /** Un expediente devuelto para subsanar. Los tres estados comparten prefijo por diseno. */
    private static boolean fueObservado(String estadoExpediente) {
        return estadoExpediente != null && estadoExpediente.startsWith("OBSERVADO_");
    }

    public Pagina buscar(Filtros filtros, AuthenticatedUser usuario, boolean solicitarGlobal) {
        boolean global = solicitarGlobal && usuario.isAdmin();

        StringBuilder where = new StringBuilder(" WHERE 1=1 ");
        Map<String, Object> params = new LinkedHashMap<>();

        if (!global) {
            aplicarAlcance(where, params, usuario);
        }

        // Cada palabra por subcadena en cualquier campo (columna texto_busqueda, V14). Con
        // to_tsvector "5012" no encontraba "VB5012-08-26": comparaba palabras enteras.
        where.append(com.dpworld.paycontrol.repo.BusquedaTexto.condicion(
                filtros.q(), List.of("texto_busqueda"), params));

        agregarIgual(where, params, "razon_social", "razonSocial", filtros.razonSocial());
        agregarIgual(where, params, "solicitante", "solicitante", filtros.solicitante());
        agregarIgual(where, params, "tipo_operacion", "tipoOperacion", filtros.tipoOperacion());
        agregarIgual(where, params, "sede", "sede", filtros.sede());
        agregarIgual(where, params, "area_general", "areaGeneral", filtros.areaGeneral());
        agregarIgual(where, params, "area", "area", filtros.area());
        agregarIgual(where, params, "estado", "estado", filtros.estado());

        // Por situación y no por la bandera factura_subida: 365 anticipos ya rendidos la tienen en
        // false, y filtrar «sin factura» los mezclaba con lo que de verdad falta rendir.
        if (filtros.situacion() != null && !filtros.situacion().isBlank()) {
            where.append(" AND sp_id IN (SELECT s.sp_id FROM v_situacion_anticipo s WHERE s.situacion = :situacion) ");
            params.put("situacion", filtros.situacion().trim().toUpperCase(java.util.Locale.ROOT));
        }
        if (filtros.fechaDesde() != null) {
            where.append(" AND fecha >= :fechaDesde ");
            params.put("fechaDesde", java.sql.Timestamp.from(filtros.fechaDesde()));
        }
        if (filtros.fechaHasta() != null) {
            where.append(" AND fecha <= :fechaHasta ");
            params.put("fechaHasta", java.sql.Timestamp.from(filtros.fechaHasta()));
        }

        long total = contar(where.toString(), params);

        int tamano = Math.min(Math.max(filtros.tamano() == null ? 25 : filtros.tamano(), 1), TAMANO_MAXIMO);
        int pagina = Math.max(filtros.pagina() == null ? 0 : filtros.pagina(), 0);

        String columna = ORDENABLES.getOrDefault(
                filtros.ordenarPor() == null ? "fecha" : filtros.ordenarPor(), "fecha");
        String direccion = "asc".equalsIgnoreCase(filtros.direccion()) ? "ASC" : "DESC";

        // Al buscar, primero los anticipos cuyo codigo o numero contiene lo escrito: quien teclea
        // "5012" busca el VB5012-08-26, no los que llevan esa cifra en un RUC o un importe.
        String prioridad = "";
        if (params.containsKey("busqueda0")) {
            prioridad = "CASE WHEN lower(COALESCE(codigo_anticipo, '')) LIKE :busqueda0 ESCAPE '\\' "
                    + "OR sp_id::text LIKE :busqueda0 ESCAPE '\\' THEN 0 ELSE 1 END, ";
        }

        String sql = """
                SELECT sp_id, codigo_anticipo, fecha, solicitante, razon_social, ruc_beneficiario,
                       moneda, importe, referencia_bl, referencia_bk, tipo_operacion, concepto,
                       cliente, estado, status_aprob, factura_subida, n_factura, integral,
                       tipo_anticipo, pdf_generado,
                       observaciones, area_general, area, email_usuario, adjuntos_count, sede,
                       -- Subconsulta y no JOIN: `expediente` tambien tiene `area_general` y el
                       -- WHERE de arriba usa columnas sin cualificar, asi que un JOIN las
                       -- volveria ambiguas. Va contra la clave primaria, es una busqueda directa.
                       (SELECT e.estado FROM expediente e WHERE e.anticipo_sp_id = anticipo.sp_id)
                           AS expediente_estado,
                       (SELECT s.situacion FROM v_situacion_anticipo s WHERE s.sp_id = anticipo.sp_id)
                           AS situacion,
                       (SELECT s.pago_por_confirmar FROM v_situacion_anticipo s WHERE s.sp_id = anticipo.sp_id)
                           AS pago_por_confirmar,
                       (SELECT GREATEST(0, EXTRACT(EPOCH FROM (n.anulado_en + INTERVAL '5 minutes' - NOW())))::bigint
                        FROM anulacion n
                        WHERE n.anticipo_sp_id = anticipo.sp_id AND n.deshecho_en IS NULL
                        ORDER BY n.anulado_en DESC LIMIT 1) AS segundos_deshacer,
                       (SELECT 'Saldo de ' || p.codigo_original_despues || ' · importe original '
                               || COALESCE(p.moneda || ' ', '') || p.importe_antes
                        FROM particion p WHERE p.saldo_sp_id = anticipo.sp_id) AS info_saldo,
                       (SELECT 'Rendido en parte: saldo en ' || string_agg(p.codigo_saldo, ', ' ORDER BY p.id)
                               || ' · importe original ' || COALESCE(MIN(p.moneda) || ' ', '') || MAX(p.importe_antes)
                        FROM particion p WHERE p.original_sp_id = anticipo.sp_id) AS info_partido,
                       status_aprob = 'Approved' AND pdf_generado AS partible,
                       archivado_en IS NOT NULL AS en_historico
                FROM anticipo
                """ + where + " ORDER BY " + prioridad + columna + " " + direccion + ", sp_id DESC "
                + " LIMIT :limite OFFSET :desplazamiento";

        var spec = jdbc.sql(sql);
        for (Map.Entry<String, Object> e : params.entrySet()) {
            spec = spec.param(e.getKey(), e.getValue());
        }
        // Resueltos una vez, no por fila: dentro del mapeo serian una consulta por registro.
        String emailPropio = usuario.email().toLowerCase(Locale.ROOT);
        List<String> misNombres = identidad.nombresDeEjecutivo(usuario.email());
        Set<String> misAreas = identidad.areasAdministradas(usuario.email());

        List<Fila> filas = spec
                .param("limite", tamano)
                .param("desplazamiento", (long) pagina * tamano)
                .query((rs, n) -> {
                    String email = rs.getString("email_usuario");
                    String solicitante = rs.getString("solicitante");
                    boolean facturaSubida = rs.getBoolean("factura_subida");
                    String estado = rs.getString("estado");
                    String situacion = rs.getString("situacion");
                    // Quien registro, el ejecutivo a cuyo nombre se pidio, o un administrador.
                    boolean puedeRendir = (email != null && email.equalsIgnoreCase(emailPropio))
                            || (solicitante != null
                                && misNombres.stream().anyMatch(solicitante::equalsIgnoreCase))
                            || usuario.isAdmin()
                            || perteneceA(misAreas, rs.getString("area"));
                    return new Fila(
                            rs.getLong("sp_id"),
                            rs.getString("codigo_anticipo"),
                            instante(rs.getTimestamp("fecha")),
                            solicitante,
                            rs.getString("razon_social"),
                            rs.getString("ruc_beneficiario"),
                            rs.getString("moneda"),
                            rs.getBigDecimal("importe"),
                            rs.getString("referencia_bl"),
                            rs.getString("referencia_bk"),
                            rs.getString("tipo_operacion"),
                            rs.getString("concepto"),
                            rs.getString("cliente"),
                            estado,
                            rs.getString("status_aprob"),
                            facturaSubida,
                            rs.getString("n_factura"),
                            rs.getString("integral"),
                            rs.getString("observaciones"),
                            rs.getString("area_general"),
                            rs.getString("area"),
                            email,
                            rs.getInt("adjuntos_count"),
                            // Y solo mientras el anticipo siga vivo.
                            //
                            // Con una factura ya enviada normalmente no hay nada que rendir, pero
                            // si un area devolvio el expediente para subsanar hay que poder
                            // reemplazarla: devolver algo solo tiene sentido si se puede corregir.
                            // Sin esta excepcion los estados OBSERVADO_* eran un callejon sin salida.
                            //
                            // No se rinde lo que no se ha pagado ni lo ya terminado: la factura de
                            // un pago que no ocurrio no existe, y un cerrado no admite otra.
                            puedeRendir
                            && !SituacionService.SIN_RENDICION.contains(situacion)
                            && (!facturaSubida || fueObservado(rs.getString("expediente_estado"))),
                            rs.getString("expediente_estado"),
                            rs.getString("sede"),
                            situacion,
                            // Tambien con la factura ya rendida: rendir no prueba el pago.
                            puedeRendir && rs.getBoolean("pago_por_confirmar"),
                            usuario.isAdmin() || perteneceA(misAreas, rs.getString("area")),
                            rs.getLong("segundos_deshacer"),
                            rs.getString("tipo_anticipo"),
                            puedeRendir && "Anticipo directo".equals(rs.getString("tipo_anticipo"))
                                    && "Pendiente".equals(estado) && rs.getBoolean("pdf_generado"),
                            rs.getString("info_saldo") != null ? rs.getString("info_saldo") : rs.getString("info_partido"),
                            rs.getBoolean("partible"),
                            rs.getString("info_saldo") != null
                                    && (SituacionService.PENDIENTE_FACTURA.equals(situacion)
                                        || SituacionService.PAGO_POR_CONFIRMAR.equals(situacion))
                                    && (puedeRendir || usuario.tieneRol(com.dpworld.paycontrol.security.AuthenticatedUser.Role.COSTOS)),
                            rs.getBoolean("en_historico"));
                })
                .list();

        return new Pagina(filas, total, pagina, tamano, global);
    }

    /** {@code anticipo.area} guarda la etiqueta ("Dry"); las claves de area van en mayusculas. */
    private static boolean perteneceA(Set<String> areas, String areaDelAnticipo) {
        return areaDelAnticipo != null
               && areas.stream().anyMatch(a -> a.equalsIgnoreCase(areaDelAnticipo.trim()));
    }

    private long contar(String where, Map<String, Object> params) {
        var spec = jdbc.sql("SELECT COUNT(*) FROM anticipo " + where);
        for (Map.Entry<String, Object> e : params.entrySet()) {
            spec = spec.param(e.getKey(), e.getValue());
        }
        return spec.query(Long.class).single();
    }

    /** Valores diferenciados presentes en el alcance del usuario, para poblar los desplegables. */
    public Map<String, List<String>> opcionesDeFiltro(AuthenticatedUser usuario, boolean global) {
        Map<String, List<String>> opciones = new LinkedHashMap<>();
        opciones.put("estados", distintos("estado", usuario, global && usuario.isAdmin()));
        opciones.put("tiposOperacion", distintos("tipo_operacion", usuario, global && usuario.isAdmin()));
        opciones.put("sedes", distintos("sede", usuario, global && usuario.isAdmin()));
        opciones.put("areas", distintos("area", usuario, global && usuario.isAdmin()));
        opciones.put("solicitantes", distintos("solicitante", usuario, global && usuario.isAdmin()));
        return opciones;
    }

    private List<String> distintos(String columna, AuthenticatedUser usuario, boolean global) {
        // 'columna' nunca llega del cliente: solo se invoca con literales de este archivo.
        StringBuilder where = new StringBuilder(" WHERE " + columna + " IS NOT NULL ");
        Map<String, Object> params = new LinkedHashMap<>();
        if (!global) {
            // El mismo alcance que las filas. Con un criterio mas estrecho, los desplegables
            // ofrecerian menos valores de los que el usuario puede ver, y filtrar por uno de los
            // que faltan seria imposible aunque tuviera resultados.
            aplicarAlcance(where, params, usuario);
        }
        var spec = jdbc.sql("SELECT DISTINCT " + columna + " AS v FROM anticipo " + where
                            + " ORDER BY v LIMIT 200");
        for (Map.Entry<String, Object> e : params.entrySet()) {
            spec = spec.param(e.getKey(), e.getValue());
        }
        return new ArrayList<>(spec.query(String.class).list());
    }

    /**
     * Alcance de un usuario no administrador: lo que registro, lo que se pidio a su nombre y, si
     * administra alguna area, todo lo de esas areas.
     *
     * <p>{@code anticipo.area} guarda la etiqueta ("Dry", "FFWW Operaciones") y las claves de
     * area van en mayusculas, de ahi el UPPER.
     */
    private void aplicarAlcance(StringBuilder where, Map<String, Object> params,
                                AuthenticatedUser usuario) {
        // Los nombres salen de IdentidadService, no de usuario.displayName(): ese lo escribe el
        // propio usuario al registrarse y no tiene por que coincidir con el de la lista de
        // cuentas, asi que el alcance quedaba a merced de como alguien tecleara su nombre.
        List<String> nombres = identidad.nombresParaConsulta(usuario.email());

        where.append(" AND (LOWER(email_usuario) = :emailPropio OR LOWER(solicitante) IN (:nombresPropios)");
        params.put("emailPropio", usuario.email().toLowerCase(Locale.ROOT));
        params.put("nombresPropios", nombres);

        Set<String> areas = identidad.areasAdministradas(usuario.email());
        if (!areas.isEmpty()) {
            where.append(" OR UPPER(area) IN (:areasAdmin)");
            params.put("areasAdmin", areas);
        }
        where.append(") ");
    }

    private static void agregarIgual(StringBuilder where, Map<String, Object> params,
                                     String columna, String parametro, String valor) {
        if (tieneTexto(valor)) {
            where.append(" AND LOWER(").append(columna).append(") = :").append(parametro).append(' ');
            params.put(parametro, valor.trim().toLowerCase(Locale.ROOT));
        }
    }

    private static boolean tieneTexto(String valor) {
        return valor != null && !valor.isBlank();
    }

    private static Instant instante(java.sql.Timestamp ts) {
        return ts == null ? null : ts.toInstant();
    }
}
