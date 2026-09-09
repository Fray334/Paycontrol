package com.dpworld.paycontrol.service;

import com.dpworld.paycontrol.security.AuditService;
import com.dpworld.paycontrol.security.AuthenticatedUser;
import com.dpworld.paycontrol.security.AuthenticatedUser.Role;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Flujo documental del anticipo entre Costos, Mesa de Partes y Contabilidad.
 *
 * <h2>El recorrido</h2>
 *
 * <pre>
 *   rendicion            Costos              Mesa de Partes        Contabilidad
 *   (factura)  ──────▶  EN_COSTOS  ──────▶  EN_MESA_PARTES  ──────▶  EN_CONTABILIDAD  ──▶ CERRADO
 *                          │  ▲                  │  ▲                     │
 *                 observa  ▼  │ subsana  observa ▼  │ responde    observa ▼
 *            OBSERVADO_POR_COSTOS      OBSERVADO_POR_MESA      OBSERVADO_POR_CONTABILIDAD
 * </pre>
 *
 * <h2>Que se escribe en SharePoint y que no</h2>
 *
 * Solo los tres estados que la lista ya contempla: {@code EN_COSTOS} como "Enviado a costos",
 * {@code OBSERVADO_POR_COSTOS} como "En revision" y {@code CERRADO} como "Rendido a
 * contabilidad". Los intermedios se quedan aqui porque la columna Estado no tiene donde guardar
 * el porque de una devolucion, y un rebote sin motivo, autor y fecha no sirve de nada.
 *
 * <h2>Adjuntos</h2>
 *
 * Solo hay dos momentos en los que entran archivos: cuando se rinde la factura y cuando Costos
 * anade el acta y la orden de compra. Todos los demas intercambios son observaciones de texto.
 * Por eso {@link #enviarAMesaDePartes} exige que ambos documentos existan: dejar pasar el
 * expediente sin ellos convierte el requisito en una costumbre que unos siguen y otros no.
 */
@Service
public class ExpedienteService {

    private static final Logger log = LoggerFactory.getLogger(ExpedienteService.class);

    public static final String EN_COSTOS = "EN_COSTOS";
    public static final String OBSERVADO_POR_COSTOS = "OBSERVADO_POR_COSTOS";
    public static final String EN_MESA_PARTES = "EN_MESA_PARTES";
    public static final String OBSERVADO_POR_MESA = "OBSERVADO_POR_MESA";
    public static final String EN_CONTABILIDAD = "EN_CONTABILIDAD";
    public static final String OBSERVADO_POR_CONTABILIDAD = "OBSERVADO_POR_CONTABILIDAD";
    public static final String CERRADO = "CERRADO";

    /** Estados que se reflejan en la columna Estado de la lista de SharePoint. */
    private static final Map<String, String> ESTADO_EN_SHAREPOINT = Map.of(
            EN_COSTOS, "Enviado a costos",
            OBSERVADO_POR_COSTOS, "En revisión",
            CERRADO, "Rendido a contabilidad");

    /** Estados que atiende cada bandeja. */
    private static final Map<Role, List<String>> BANDEJA = Map.of(
            Role.COSTOS, List.of(EN_COSTOS, OBSERVADO_POR_MESA),
            Role.MESA_PARTES, List.of(EN_MESA_PARTES, OBSERVADO_POR_CONTABILIDAD),
            Role.CONTABILIDAD, List.of(EN_CONTABILIDAD));

    private final JdbcClient jdbc;
    private final IdentidadService identidad;
    private final AuditService audit;
    private final com.dpworld.paycontrol.graph.SharePointListClient listClient;

    public ExpedienteService(JdbcClient jdbc, IdentidadService identidad, AuditService audit,
                             com.dpworld.paycontrol.graph.SharePointListClient listClient) {
        this.jdbc = jdbc;
        this.identidad = identidad;
        this.audit = audit;
        this.listClient = listClient;
    }

    public record Evento(long id, String tipo, String estadoAnterior, String estadoNuevo,
                         String actorEmail, String actorRol, String comentario, Instant creadoEn) {
    }

    public record FilaBandeja(long anticipoSpId, String codigoAnticipo, String estado,
                              String areaGeneral, String area, String solicitante,
                              String razonSocial, String moneda, java.math.BigDecimal importe,
                              Instant fecha, Instant actualizadoEn, int documentos,
                              String ultimaObservacion) {
    }

    // ---------------------------------------------------------------------------------
    // Apertura
    // ---------------------------------------------------------------------------------

    /**
     * Abre o reabre el expediente al rendir la factura.
     *
     * <p>Se llama tambien cuando ya existe: una subsanacion es rendir de nuevo, y el expediente
     * vuelve a Costos con el evento que lo explica.
     */
    @Transactional
    public void alRendirFactura(long anticipoSpId, AuthenticatedUser usuario) {
        String anterior = estadoActual(anticipoSpId);
        String areaGeneral = jdbc.sql("SELECT area_general FROM anticipo WHERE sp_id = :id")
                .param("id", anticipoSpId).query(String.class).optional().orElse(null);

        jdbc.sql("""
                    INSERT INTO expediente (anticipo_sp_id, estado, area_general)
                    VALUES (:id, :estado, :area)
                    ON CONFLICT (anticipo_sp_id) DO UPDATE
                    SET estado = EXCLUDED.estado, area_general = EXCLUDED.area_general,
                        actualizado_en = NOW()
                    """)
                .param("id", anticipoSpId)
                .param("estado", EN_COSTOS)
                .param("area", areaGeneral)
                .update();

        registrar(anticipoSpId, anterior == null ? "ENVIO" : "SUBSANACION", anterior, EN_COSTOS,
                usuario.email(), "SOLICITANTE",
                anterior == null ? "Factura rendida" : "Rendicion corregida");
    }

    // ---------------------------------------------------------------------------------
    // Transiciones
    // ---------------------------------------------------------------------------------

    @Transactional
    public void observar(long anticipoSpId, String comentario, AuthenticatedUser usuario) {
        exigirComentario(comentario);
        String actual = exigirExpediente(anticipoSpId);

        String destino = switch (actual) {
            case EN_COSTOS -> {
                exigirRol(usuario, Role.COSTOS);
                yield OBSERVADO_POR_COSTOS;
            }
            case EN_MESA_PARTES -> {
                exigirRol(usuario, Role.MESA_PARTES);
                yield OBSERVADO_POR_MESA;
            }
            case EN_CONTABILIDAD -> {
                exigirRol(usuario, Role.CONTABILIDAD);
                yield OBSERVADO_POR_CONTABILIDAD;
            }
            default -> throw new ReglaNegocioException(
                    "En el estado actual (" + etiqueta(actual) + ") no corresponde observar");
        };

        mover(anticipoSpId, actual, destino, "OBSERVACION", comentario, usuario, rolDe(actual));
    }

    /** Costos devuelve al rendidor un expediente que le observo Mesa de Partes. */
    @Transactional
    public void devolverAlRendidor(long anticipoSpId, String comentario, AuthenticatedUser usuario) {
        exigirComentario(comentario);
        String actual = exigirExpediente(anticipoSpId);
        if (!OBSERVADO_POR_MESA.equals(actual) && !EN_COSTOS.equals(actual)) {
            throw new ReglaNegocioException(
                    "Solo se puede devolver al rendidor desde la bandeja de Costos");
        }
        exigirRol(usuario, Role.COSTOS);
        mover(anticipoSpId, actual, OBSERVADO_POR_COSTOS, "DEVOLUCION", comentario, usuario, "COSTOS");
    }

    @Transactional
    public void enviarAMesaDePartes(long anticipoSpId, String comentario, AuthenticatedUser usuario) {
        String actual = exigirExpediente(anticipoSpId);
        if (!EN_COSTOS.equals(actual) && !OBSERVADO_POR_MESA.equals(actual)) {
            throw new ReglaNegocioException(
                    "Este expediente no está en Costos (" + etiqueta(actual) + ")");
        }
        exigirRol(usuario, Role.COSTOS);
        exigirDocumentos(anticipoSpId);
        mover(anticipoSpId, actual, EN_MESA_PARTES, "VISTO_BUENO", comentario, usuario, "COSTOS");
    }

    @Transactional
    public void enviarAContabilidad(long anticipoSpId, String comentario, AuthenticatedUser usuario) {
        String actual = exigirExpediente(anticipoSpId);
        if (!EN_MESA_PARTES.equals(actual) && !OBSERVADO_POR_CONTABILIDAD.equals(actual)) {
            throw new ReglaNegocioException(
                    "Este expediente no está en Mesa de Partes (" + etiqueta(actual) + ")");
        }
        exigirRol(usuario, Role.MESA_PARTES);
        mover(anticipoSpId, actual, EN_CONTABILIDAD, "VISTO_BUENO", comentario, usuario, "MESA_PARTES");
    }

    /** Mesa de Partes devuelve a Costos, o Contabilidad devuelve a Mesa de Partes. */
    @Transactional
    public void devolverAlAreaAnterior(long anticipoSpId, String comentario, AuthenticatedUser usuario) {
        exigirComentario(comentario);
        String actual = exigirExpediente(anticipoSpId);

        String destino = switch (actual) {
            case OBSERVADO_POR_MESA, EN_MESA_PARTES -> {
                exigirRol(usuario, Role.MESA_PARTES);
                yield EN_COSTOS;
            }
            case OBSERVADO_POR_CONTABILIDAD, EN_CONTABILIDAD -> {
                exigirRol(usuario, Role.CONTABILIDAD);
                yield EN_MESA_PARTES;
            }
            default -> throw new ReglaNegocioException(
                    "No hay area anterior a la que devolver desde " + etiqueta(actual));
        };
        mover(anticipoSpId, actual, destino, "DEVOLUCION", comentario, usuario, rolDe(actual));
    }

    @Transactional
    public void cerrar(long anticipoSpId, String comentario, AuthenticatedUser usuario) {
        String actual = exigirExpediente(anticipoSpId);
        if (!EN_CONTABILIDAD.equals(actual)) {
            throw new ReglaNegocioException(
                    "Solo Contabilidad cierra la rendición, y este expediente está en "
                    + etiqueta(actual));
        }
        exigirRol(usuario, Role.CONTABILIDAD);
        mover(anticipoSpId, actual, CERRADO, "CIERRE", comentario, usuario, "CONTABILIDAD");
    }

    // ---------------------------------------------------------------------------------
    // Consulta
    // ---------------------------------------------------------------------------------

    /**
     * Contenido de una bandeja.
     *
     * <p>El alcance por area se aplica en SQL, no al pintar: filtrar en el cliente mostraria en
     * el contador un numero que no corresponde a lo que se ve, y bastaria mirar la respuesta de
     * la red para leer expedientes de otra area.
     */
    public List<FilaBandeja> bandeja(Role rol, AuthenticatedUser usuario) {
        exigirRol(usuario, rol);
        List<String> estados = BANDEJA.get(rol);
        if (estados == null) {
            throw new ReglaNegocioException("Ese rol no tiene bandeja");
        }
        Set<String> areas = identidad.alcanceDelRol(rol);

        StringBuilder sql = new StringBuilder("""
                SELECT e.anticipo_sp_id, e.estado, e.actualizado_en,
                       a.codigo_anticipo, a.area_general, a.area, a.solicitante, a.razon_social,
                       a.moneda, a.importe, a.fecha, a.adjuntos_count,
                       (SELECT ev.comentario FROM expediente_evento ev
                         WHERE ev.anticipo_sp_id = e.anticipo_sp_id
                           AND ev.tipo IN ('OBSERVACION', 'DEVOLUCION')
                         ORDER BY ev.creado_en DESC LIMIT 1) AS ultima_observacion
                FROM expediente e
                JOIN anticipo a ON a.sp_id = e.anticipo_sp_id
                WHERE e.estado IN (:estados)
                """);
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("estados", estados);
        if (!areas.isEmpty()) {
            sql.append(" AND e.area_general IN (:areas) ");
            params.put("areas", areas);
        }
        sql.append(" ORDER BY e.actualizado_en ASC ");

        var spec = jdbc.sql(sql.toString());
        for (Map.Entry<String, Object> p : params.entrySet()) {
            spec = spec.param(p.getKey(), p.getValue());
        }
        return spec.query((rs, n) -> new FilaBandeja(
                        rs.getLong("anticipo_sp_id"),
                        rs.getString("codigo_anticipo"),
                        rs.getString("estado"),
                        rs.getString("area_general"),
                        rs.getString("area"),
                        rs.getString("solicitante"),
                        rs.getString("razon_social"),
                        rs.getString("moneda"),
                        rs.getBigDecimal("importe"),
                        rs.getTimestamp("fecha") == null ? null : rs.getTimestamp("fecha").toInstant(),
                        rs.getTimestamp("actualizado_en").toInstant(),
                        rs.getInt("adjuntos_count"),
                        rs.getString("ultima_observacion")))
                .list();
    }

    /** Historial completo del expediente. Visible para quien ya tiene acceso al anticipo. */
    public List<Evento> historial(long anticipoSpId) {
        return jdbc.sql("""
                    SELECT id, tipo, estado_anterior, estado_nuevo, actor_email, actor_rol,
                           comentario, creado_en
                    FROM expediente_evento WHERE anticipo_sp_id = :id ORDER BY creado_en, id
                    """)
                .param("id", anticipoSpId)
                .query((rs, n) -> new Evento(
                        rs.getLong("id"),
                        rs.getString("tipo"),
                        rs.getString("estado_anterior"),
                        rs.getString("estado_nuevo"),
                        rs.getString("actor_email"),
                        rs.getString("actor_rol"),
                        rs.getString("comentario"),
                        rs.getTimestamp("creado_en").toInstant()))
                .list();
    }

    public String estadoActual(long anticipoSpId) {
        return jdbc.sql("SELECT estado FROM expediente WHERE anticipo_sp_id = :id")
                .param("id", anticipoSpId)
                .query(String.class)
                .optional()
                .orElse(null);
    }

    /** Cuantos expedientes esperan en cada bandeja, para el contador de la navegacion. */
    public Map<String, Integer> conteos(AuthenticatedUser usuario) {
        Map<String, Integer> total = new LinkedHashMap<>();
        for (Role rol : List.of(Role.COSTOS, Role.MESA_PARTES, Role.CONTABILIDAD)) {
            if (usuario.tieneRol(rol)) {
                total.put(rol.name(), bandeja(rol, usuario).size());
            }
        }
        return total;
    }

    // ---------------------------------------------------------------------------------
    // Interno
    // ---------------------------------------------------------------------------------

    private void mover(long anticipoSpId, String desde, String hacia, String tipo,
                       String comentario, AuthenticatedUser usuario, String rol) {
        jdbc.sql("UPDATE expediente SET estado = :estado, actualizado_en = NOW() "
                 + "WHERE anticipo_sp_id = :id")
                .param("estado", hacia)
                .param("id", anticipoSpId)
                .update();

        registrar(anticipoSpId, tipo, desde, hacia, usuario.email(), rol, comentario);
        reflejarEnSharePoint(anticipoSpId, hacia);

        audit.ok(usuario.email(), "EXPEDIENTE_" + tipo, "anticipo/" + anticipoSpId,
                Map.of("desde", desde, "hacia", hacia));
        log.info("Anticipo {}: {} -> {} por {} ({})", anticipoSpId, desde, hacia, usuario.email(), rol);
    }

    /**
     * Escribe en SharePoint solo los tres estados que la lista contempla.
     *
     * <p>Un fallo aqui no revierte la transicion. El expediente es el registro que manda, y
     * dejarlo a medias porque el sitio no respondio obligaria a repetir la revision entera; la
     * reconciliacion nocturna vuelve a intentarlo. Lo que si queda es el aviso en el log.
     */
    private void reflejarEnSharePoint(long anticipoSpId, String estado) {
        String enSharePoint = estadoParaSharePoint(estado);
        if (enSharePoint == null) {
            return;
        }
        try {
            listClient.actualizarAnticipo(anticipoSpId, Map.of("Estado", enSharePoint));
            jdbc.sql("UPDATE anticipo SET estado = :estado WHERE sp_id = :id")
                    .param("estado", enSharePoint)
                    .param("id", anticipoSpId)
                    .update();
        } catch (Exception e) {
            log.warn("No se pudo escribir el estado '{}' del anticipo {} en SharePoint: {}",
                    enSharePoint, anticipoSpId, e.getMessage());
        }
    }

    private void registrar(long anticipoSpId, String tipo, String anterior, String nuevo,
                           String actor, String rol, String comentario) {
        jdbc.sql("""
                    INSERT INTO expediente_evento (anticipo_sp_id, tipo, estado_anterior,
                                                   estado_nuevo, actor_email, actor_rol, comentario)
                    VALUES (:id, :tipo, :anterior, :nuevo, :actor, :rol, :comentario)
                    """)
                .param("id", anticipoSpId)
                .param("tipo", tipo)
                .param("anterior", anterior)
                .param("nuevo", nuevo)
                .param("actor", actor)
                .param("rol", rol)
                .param("comentario", comentario)
                .update();
    }

    private String exigirExpediente(long anticipoSpId) {
        String estado = estadoActual(anticipoSpId);
        if (estado == null) {
            throw new ReglaNegocioException(
                    "Este anticipo todavía no entró al flujo: falta rendir la factura");
        }
        if (CERRADO.equals(estado)) {
            throw new ReglaNegocioException("Este expediente ya está cerrado");
        }
        return estado;
    }

    private static void exigirRol(AuthenticatedUser usuario, Role rol) {
        if (!usuario.tieneRol(rol)) {
            throw new ReglaNegocioException("No tiene el rol de " + etiquetaRol(rol));
        }
    }

    private static void exigirComentario(String comentario) {
        if (comentario == null || comentario.trim().length() < 10) {
            throw new ReglaNegocioException(
                    "Explique el motivo con al menos 10 caracteres: sin él, quien reciba la "
                    + "devolución no sabe qué corregir");
        }
    }

    /**
     * Costos no puede pasar a Mesa de Partes sin acta ni orden de compra.
     *
     * <p>Es el unico punto del flujo donde se exige un documento, y por eso conviene que falle
     * aqui y no mas adelante: si Mesa de Partes lo descubre, el expediente ya recorrio un tramo
     * para volver por donde vino.
     */
    private void exigirDocumentos(long anticipoSpId) {
        List<String> tipos = jdbc.sql("""
                    SELECT DISTINCT tipo FROM documento
                    WHERE anticipo_sp_id = :id AND activo AND origen = 'APLICACION'
                    """)
                .param("id", anticipoSpId)
                .query(String.class)
                .list();

        List<String> faltan = new ArrayList<>();
        if (!tipos.contains("ACTA")) {
            faltan.add("el acta");
        }
        if (!tipos.contains("ORDEN_COMPRA")) {
            faltan.add("la orden de compra");
        }
        if (!faltan.isEmpty()) {
            throw new ReglaNegocioException("Antes de enviar a Mesa de Partes debe adjuntar "
                                            + String.join(" y ", faltan));
        }
    }

    /** Rol responsable del estado, para dejarlo escrito en el evento. */
    private static String rolDe(String estado) {
        return switch (estado) {
            case EN_COSTOS, OBSERVADO_POR_COSTOS -> "COSTOS";
            case EN_MESA_PARTES, OBSERVADO_POR_MESA -> "MESA_PARTES";
            case EN_CONTABILIDAD, OBSERVADO_POR_CONTABILIDAD -> "CONTABILIDAD";
            default -> "SISTEMA";
        };
    }

    public static String etiqueta(String estado) {
        return switch (estado == null ? "" : estado) {
            case EN_COSTOS -> "En Costos";
            case OBSERVADO_POR_COSTOS -> "Observado por Costos";
            case EN_MESA_PARTES -> "En Mesa de Partes";
            case OBSERVADO_POR_MESA -> "Observado por Mesa de Partes";
            case EN_CONTABILIDAD -> "En Contabilidad";
            case OBSERVADO_POR_CONTABILIDAD -> "Observado por Contabilidad";
            case CERRADO -> "Rendido a contabilidad";
            default -> "Sin expediente";
        };
    }

    private static String etiquetaRol(Role rol) {
        return switch (rol) {
            case COSTOS -> "Costos";
            case MESA_PARTES -> "Mesa de Partes";
            case CONTABILIDAD -> "Contabilidad";
            default -> rol.name();
        };
    }

    /** Estado que corresponde escribir en SharePoint, o nulo si este no se refleja alli. */
    public static String estadoParaSharePoint(String estado) {
        return ESTADO_EN_SHAREPOINT.get(estado == null ? "" : estado.toUpperCase(Locale.ROOT));
    }
}
