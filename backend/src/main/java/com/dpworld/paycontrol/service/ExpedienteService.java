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

    /** Area general de FFWD en SharePoint: rinde y cierra sin pasar por las bandejas. */
    public static final String AREA_FFWD = "FFWW";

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
                              String ultimaObservacion,
                              // Los que pidio el area para poder revisar sin abrir el detalle.
                              String emailUsuario, String referenciaBl, String referenciaBk,
                              String integral, String cliente, String nFactura,
                              String tipoOperacion, String sede,
                              /* «Anticipo directo»: Costos puede adjuntar o corregir su factura. */
                              String tipoAnticipo) {
    }

    // ---------------------------------------------------------------------------------
    // Apertura
    // ---------------------------------------------------------------------------------

    /**
     * Abre o reabre el expediente al rendir la factura.
     *
     * <p>Se llama tambien cuando ya existe: una subsanacion es rendir de nuevo, y el expediente
     * vuelve a Costos con el evento que lo explica.
     *
     * <p>FFWD no pasa por las bandejas (punto 9 del 22/09): rendir lo deja «Rendido a contabilidad»
     * en SharePoint y el expediente nace ya cerrado, con el mismo evento de envio que lo explica.
     * Contabilidad recibe las facturas por correo (FacturaService).
     */
    @Transactional
    public void alRendirFactura(long anticipoSpId, AuthenticatedUser usuario, String comentario) {
        String anterior = estadoActual(anticipoSpId);
        String areaGeneral = jdbc.sql("SELECT area_general FROM anticipo WHERE sp_id = :id")
                .param("id", anticipoSpId).query(String.class).optional().orElse(null);
        boolean ffwd = AREA_FFWD.equalsIgnoreCase(areaGeneral);
        String destino = ffwd ? CERRADO : EN_COSTOS;

        jdbc.sql("""
                    INSERT INTO expediente (anticipo_sp_id, estado, area_general)
                    VALUES (:id, :estado, :area)
                    ON CONFLICT (anticipo_sp_id) DO UPDATE
                    SET estado = EXCLUDED.estado, area_general = EXCLUDED.area_general,
                        actualizado_en = NOW()
                    """)
                .param("id", anticipoSpId)
                .param("estado", destino)
                .param("area", areaGeneral)
                .update();

        // Lo que escribio quien rinde queda en el historial trazable; sin comentario se conserva el
        // texto de siempre, que al menos distingue rendir de corregir.
        String detalle = comentario != null ? comentario
                : anterior == null ? "Factura rendida" : "Rendicion corregida";
        if (ffwd) {
            detalle += " · FFWD: queda rendido a contabilidad y se envian las facturas por correo";
        }
        registrar(anticipoSpId, anterior == null ? "ENVIO" : "SUBSANACION", anterior, destino,
                usuario.email(), "SOLICITANTE", detalle);
    }

    // ---------------------------------------------------------------------------------
    // Transiciones
    // ---------------------------------------------------------------------------------

    @Transactional
    /**
     * Respuesta de quien rinde a una observacion de Costos, sin factura nueva.
     *
     * <p>No toda devolucion pide otro archivo: a veces basta explicar por que la factura que hay
     * es la correcta. Sin esta salida, la unica forma de contestar era volver a subir el mismo PDF,
     * que ensucia el expediente y no responde nada.
     */
    public void responderObservacion(long anticipoSpId, String comentario, AuthenticatedUser usuario) {
        String actual = estadoActual(anticipoSpId);
        if (!OBSERVADO_POR_COSTOS.equals(actual)) {
            throw new ReglaNegocioException("Este anticipo no está devuelto por Costos");
        }
        mover(anticipoSpId, actual, EN_COSTOS, "RESPUESTA", comentario, usuario, "SOLICITANTE");
    }

    /** Deja constancia de algo que no cambia el estado, como una correccion de datos. */
    public void anotar(long anticipoSpId, String tipo, String detalle, AuthenticatedUser usuario) {
        String actual = estadoActual(anticipoSpId);
        registrar(anticipoSpId, tipo, actual, actual, usuario.email(), "SOLICITANTE", detalle);
    }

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
                       a.email_usuario, a.referencia_bl, a.referencia_bk, a.integral,
                       a.cliente, a.n_factura, a.tipo_operacion, a.sede, a.tipo_anticipo,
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
                        rs.getString("ultima_observacion"),
                        rs.getString("email_usuario"),
                        rs.getString("referencia_bl"),
                        rs.getString("referencia_bk"),
                        rs.getString("integral"),
                        rs.getString("cliente"),
                        rs.getString("n_factura"),
                        rs.getString("tipo_operacion"),
                        rs.getString("sede"),
                        rs.getString("tipo_anticipo")))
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

    /** Quien tiene el expediente en sus manos ahora mismo. */
    public enum Responsable { RENDIDOR, COSTOS, MESA_PARTES, CONTABILIDAD, CERRADO }

    /**
     * Un expediente esta siempre bajo un unico responsable, nunca en dos casillas a la vez.
     *
     * <p>Es el invariante del modulo, y de el se deduce todo lo demas: quien puede moverlo, quien
     * puede corregir sus adjuntos y hasta cuando. Un estado observado devuelve la responsabilidad
     * a quien tiene que subsanar, no a quien observo.
     */
    public static Responsable responsableDe(String estado) {
        if (estado == null) {
            // Sin expediente el anticipo todavia no se ha rendido: es del rendidor.
            return Responsable.RENDIDOR;
        }
        return switch (estado) {
            case OBSERVADO_POR_COSTOS -> Responsable.RENDIDOR;
            case EN_COSTOS, OBSERVADO_POR_MESA -> Responsable.COSTOS;
            case EN_MESA_PARTES, OBSERVADO_POR_CONTABILIDAD -> Responsable.MESA_PARTES;
            case EN_CONTABILIDAD -> Responsable.CONTABILIDAD;
            case CERRADO -> Responsable.CERRADO;
            default -> Responsable.RENDIDOR;
        };
    }

    // ---------------------------------------------------------------------------------
    // Deshacer
    // ---------------------------------------------------------------------------------

    /** Ventana para rectificar una accion de bandeja. */
    private static final int MINUTOS_PARA_DESHACER = 5;

    /** Acciones que tiene sentido revertir: las que mueven el expediente de un area a otra. */
    private static final String TIPOS_REVERSIBLES = "('OBSERVACION','DEVOLUCION','VISTO_BUENO','CIERRE')";

    public record AccionReciente(long anticipoSpId, String codigoAnticipo, String tipo,
                                 String estadoAnterior, String estadoNuevo, String comentario,
                                 long segundosRestantes) {
    }

    /**
     * Lo que esta persona movio en los ultimos minutos y todavia puede rectificar.
     *
     * <p>Existe porque tras devolver un expediente este sale de la bandeja de quien lo devolvio
     * —pasa a un estado que esa bandeja no atiende— y con el se iria la unica forma de corregir
     * una equivocacion. Sin esta lista, el unico remedio era rehacer el ciclo entero.
     *
     * <p>Solo se ofrece si el expediente sigue exactamente donde lo dejo: si otra area ya lo
     * movio, deshacer pisaria trabajo ajeno.
     */
    public List<AccionReciente> accionesRecientes(AuthenticatedUser usuario, Role bandeja) {
        return jdbc.sql("""
                        SELECT v.anticipo_sp_id, a.codigo_anticipo, v.tipo, v.estado_anterior,
                               v.estado_nuevo, v.comentario,
                               EXTRACT(EPOCH FROM (v.creado_en
                                   + make_interval(mins => :ventana) - NOW()))::bigint AS restantes
                        FROM expediente_evento v
                        JOIN expediente e ON e.anticipo_sp_id = v.anticipo_sp_id
                        LEFT JOIN anticipo a ON a.sp_id = v.anticipo_sp_id
                        WHERE LOWER(v.actor_email) = LOWER(:email)
                          -- Deshace el area que actuo, no la persona. Con una cuenta que
                          -- acumula roles, filtrar solo por correo dejaba que Costos revirtiera
                          -- una devolucion de Mesa de Partes y quedara registrada como suya.
                          AND v.actor_rol = :rol
                          AND v.creado_en > NOW() - make_interval(mins => :ventana)
                          AND v.tipo IN """ + TIPOS_REVERSIBLES + """
                          AND v.estado_anterior IS NOT NULL
                          AND e.estado = v.estado_nuevo
                          AND v.id = (SELECT MAX(v2.id) FROM expediente_evento v2
                                      WHERE v2.anticipo_sp_id = v.anticipo_sp_id)
                          -- Si el area que lo recibio ya toco sus documentos, deshacer le
                          -- retiraria el expediente de las manos con el trabajo a medias.
                          AND NOT EXISTS (SELECT 1 FROM documento d
                                          WHERE d.anticipo_sp_id = v.anticipo_sp_id
                                            AND (d.creado_en > v.creado_en
                                                 OR d.actualizado_en > v.creado_en))
                        ORDER BY v.creado_en DESC
                        """)
                .param("email", usuario.email())
                .param("rol", bandeja.name())
                .param("ventana", MINUTOS_PARA_DESHACER)
                .query((rs, n) -> new AccionReciente(
                        rs.getLong("anticipo_sp_id"),
                        rs.getString("codigo_anticipo"),
                        rs.getString("tipo"),
                        rs.getString("estado_anterior"),
                        rs.getString("estado_nuevo"),
                        rs.getString("comentario"),
                        Math.max(0, rs.getLong("restantes"))))
                .list();
    }

    /**
     * Devuelve el expediente al estado en que estaba antes de la ultima accion de esta persona.
     *
     * <p>El evento equivocado <b>no se borra</b>: se anade una {@code REVERSION} que deja las dos
     * cosas visibles. Un historial que se puede maquillar no sirve para discutir quien retraso
     * que, y ese historial es justamente lo que da valor al modulo.
     *
     * <p>A diferencia del resto de transiciones, aqui se escribe <b>primero en SharePoint</b> y
     * si eso falla no se toca nada mas. En una transicion normal el expediente manda y un fallo
     * del sitio lo arregla la reconciliacion; en una reversion no, porque el usuario acaba de
     * decir que el estado que se publico esta mal: dejarlo publicado mientras el espejo dice
     * otra cosa es el peor de los dos mundos.
     */
    @Transactional
    public void deshacer(long anticipoSpId, AuthenticatedUser usuario, Role bandeja) {
        exigirRol(usuario, bandeja);
        AccionReciente accion = accionesRecientes(usuario, bandeja).stream()
                .filter(a -> a.anticipoSpId() == anticipoSpId)
                .findFirst()
                .orElseThrow(() -> new ReglaNegocioException(
                        "Ya no se puede deshacer: han pasado más de " + MINUTOS_PARA_DESHACER
                        + " minutos, la acción fue de otra área, o el expediente ya se movió "
                        + "o se editó después."));

        // Efectivo y no directo: al revertir un cierre se vuelve a EN_CONTABILIDAD, que no se
        // refleja en la lista. Sin esto no habia nada que escribir y SharePoint se quedaba en
        // "Rendido a contabilidad" con el expediente ya devuelto.
        String enSharePoint = estadoSharePointEfectivo(accion.estadoAnterior());
        if (enSharePoint != null) {
            try {
                listClient.actualizarAnticipo(anticipoSpId, Map.of("Estado", enSharePoint));
                jdbc.sql("UPDATE anticipo SET estado = :estado WHERE sp_id = :id")
                        .param("estado", enSharePoint)
                        .param("id", anticipoSpId)
                        .update();
            } catch (Exception e) {
                log.warn("No se pudo revertir en SharePoint el anticipo {}: {}",
                        anticipoSpId, e.getMessage());
                throw new ReglaNegocioException(
                        "No se pudo revertir el estado en SharePoint, así que no se cambió nada. "
                        + "Inténtelo de nuevo en unos segundos.");
            }
        }

        jdbc.sql("UPDATE expediente SET estado = :estado, actualizado_en = NOW() "
                 + "WHERE anticipo_sp_id = :id")
                .param("estado", accion.estadoAnterior())
                .param("id", anticipoSpId)
                .update();

        registrar(anticipoSpId, "REVERSION", accion.estadoNuevo(), accion.estadoAnterior(),
                usuario.email(), rolDe(accion.estadoAnterior()),
                "Se deshizo: " + etiqueta(accion.estadoNuevo()));

        audit.ok(usuario.email(), "EXPEDIENTE_REVERSION", "anticipo/" + anticipoSpId,
                Map.of("desde", accion.estadoNuevo(), "hacia", accion.estadoAnterior()));
        log.info("Anticipo {}: reversion {} -> {} por {}",
                anticipoSpId, accion.estadoNuevo(), accion.estadoAnterior(), usuario.email());
    }

    // ---------------------------------------------------------------------------------
    // Anular y reasignar (administradores)
    // ---------------------------------------------------------------------------------

    /**
     * Cierra el expediente de un anticipo anulado. Sin expediente —no se habia rendido— no hay
     * nada que cerrar y la anulacion queda solo en su tabla.
     *
     * @return el estado que tenia, para poder deshacer; nulo si no habia expediente
     */
    @Transactional
    public String alAnular(long anticipoSpId, String motivo, AuthenticatedUser admin) {
        String anterior = estadoActual(anticipoSpId);
        if (anterior == null) {
            return null;
        }
        // Sin reflejar en SharePoint: CERRADO se publica como «Rendido a contabilidad», y eso pisaba
        // el «Anulado» que GestionAnticipoService acababa de escribir (VBP5665-09-26, 26/09/2026).
        // El Estado de un anulado lo escribe solo quien anula.
        moverSinPublicar(anticipoSpId, anterior, CERRADO, "ANULACION", "Anulado: " + motivo, admin, "ADMINISTRADOR");
        return anterior;
    }

    /** Devuelve el expediente adonde estaba antes de anular. El evento de anulacion se conserva. */
    @Transactional
    public void alDeshacerAnulacion(long anticipoSpId, String anterior, AuthenticatedUser admin) {
        if (anterior == null || estadoActual(anticipoSpId) == null) {
            return;
        }
        // Tampoco aqui: el Estado de antes lo repone GestionAnticipoService con el valor exacto que
        // tenia, no el que se deduciria del expediente.
        moverSinPublicar(anticipoSpId, CERRADO, anterior, "REVERSION", "Se deshizo la anulación", admin,
                "ADMINISTRADOR");
    }

    /**
     * Cierra el expediente de un saldo que se da por aplicado sin factura (fase 6). Como al anular,
     * sin publicar: el Estado «Aplicado» lo escribe quien cierra el saldo.
     */
    @Transactional
    public void alAplicarSaldo(long anticipoSpId, String motivo, AuthenticatedUser usuario, String rol) {
        String anterior = estadoActual(anticipoSpId);
        if (anterior == null || CERRADO.equals(anterior)) {
            return;
        }
        moverSinPublicar(anticipoSpId, anterior, CERRADO, "CIERRE", "Saldo aplicado sin factura: " + motivo, usuario, rol);
    }

    /** Deja la reasignacion en el historial del expediente, si lo hay; no cambia su estado. */
    public void anotarReasignacion(long anticipoSpId, String detalle, AuthenticatedUser admin) {
        String actual = estadoActual(anticipoSpId);
        if (actual != null) {
            registrar(anticipoSpId, "REASIGNACION", actual, actual, admin.email(), "ADMINISTRADOR", detalle);
        }
    }

    // ---------------------------------------------------------------------------------
    // Interno
    // ---------------------------------------------------------------------------------

    private void mover(long anticipoSpId, String desde, String hacia, String tipo,
                       String comentario, AuthenticatedUser usuario, String rol) {
        moverSinPublicar(anticipoSpId, desde, hacia, tipo, comentario, usuario, rol);
        reflejarEnSharePoint(anticipoSpId, hacia);
    }

    /**
     * Mueve el expediente sin escribir su Estado en SharePoint. Para las operaciones que escriben
     * ellas mismas un Estado que el expediente no sabe expresar, como «Anulado».
     */
    private void moverSinPublicar(long anticipoSpId, String desde, String hacia, String tipo,
                                  String comentario, AuthenticatedUser usuario, String rol) {
        jdbc.sql("UPDATE expediente SET estado = :estado, actualizado_en = NOW() "
                 + "WHERE anticipo_sp_id = :id")
                .param("estado", hacia)
                .param("id", anticipoSpId)
                .update();

        registrar(anticipoSpId, tipo, desde, hacia, usuario.email(), rol, comentario);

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

    /**
     * Crea el expediente de los anticipos que ya venian con estado desde SharePoint.
     *
     * <p>Hace falta porque el expediente solo nacia cuando la rendicion pasaba por PayControl.
     * Todo lo anterior —162 anticipos en "Enviado a costos" el dia que se detecto— era invisible
     * para las bandejas: Costos abria la suya y la veia vacia mientras el trabajo estaba ahi.
     *
     * <p>Solo se rellenan los que faltan, y nunca se toca uno existente. Es la regla que hace
     * seguro llamar a esto en cada pasada de sincronizacion: los estados intermedios
     * ({@code EN_MESA_PARTES} y compania) no existen en SharePoint, asi que derivarlos de su
     * columna Estado los destruiria.
     *
     * <p>Cada expediente sembrado estrena su historial con un evento que dice de donde salio.
     * Sin el, la linea de tiempo apareceria vacia y no habria forma de distinguir un expediente
     * importado de uno que nadie ha movido.
     */
    @Transactional
    public int sembrarDesdeEspejo() {
        int sembrados = jdbc.sql("""
                        WITH nuevos AS (
                            INSERT INTO expediente (anticipo_sp_id, estado, area_general)
                            SELECT a.sp_id,
                                   CASE a.estado
                                       WHEN 'Enviado a costos'       THEN 'EN_COSTOS'
                                       WHEN 'En revisión'            THEN 'OBSERVADO_POR_COSTOS'
                                       WHEN 'Rendido a contabilidad' THEN 'CERRADO'
                                   END,
                                   a.area_general
                            FROM anticipo a
                            WHERE a.estado IN ('Enviado a costos', 'En revisión',
                                               'Rendido a contabilidad')
                              AND NOT EXISTS (SELECT 1 FROM expediente e
                                              WHERE e.anticipo_sp_id = a.sp_id)
                            ON CONFLICT (anticipo_sp_id) DO NOTHING
                            RETURNING anticipo_sp_id, estado
                        )
                        INSERT INTO expediente_evento (anticipo_sp_id, tipo, estado_anterior,
                                                       estado_nuevo, actor_email, actor_rol,
                                                       comentario)
                        SELECT n.anticipo_sp_id, 'ENVIO', NULL, n.estado, 'sistema', 'SISTEMA',
                               'Estado inicial tomado del histórico de SharePoint'
                        FROM nuevos n
                        """)
                .update();

        if (sembrados > 0) {
            log.info("Expedientes sembrados desde el espejo: {}", sembrados);
        }
        return sembrados;
    }

    /**
     * Alinea el expediente con el Estado de SharePoint cuando alguien lo cambio fuera de PayControl.
     *
     * <p>SharePoint es la fuente de verdad, pero solo representa tres estados: «Enviado a costos»,
     * «En revision» y «Rendido a contabilidad». Se corrige el expediente cuando es
     * <b>incompatible</b> con el de SharePoint:
     * <ul>
     *   <li>«En revision» exige OBSERVADO_POR_COSTOS;</li>
     *   <li>«Rendido a contabilidad» exige CERRADO;</li>
     *   <li>«Enviado a costos» no admite OBSERVADO_POR_COSTOS ni CERRADO. Si admite estar en Mesa
     *       de Partes o en Contabilidad: SharePoint dice «Enviado a costos» durante todo el recorrido.</li>
     * </ul>
     *
     * <p><b>Solo si SharePoint cambio despues</b> del ultimo movimiento del expediente. Sin esa
     * condicion, una accion de Costos cuya escritura en SharePoint hubiera fallado se desharia en
     * la siguiente sincronizacion, sin que nadie se enterase: el espejo seguiria con el estado viejo
     * y esto lo tomaria por bueno.
     *
     * <p>Cada correccion deja un evento SINCRONIZACION en el historial del expediente.
     *
     * @return expedientes corregidos
     */
    public int alinearConSharePoint() {
        int corregidos = jdbc.sql("""
                        WITH objetivo AS (
                            SELECT e.anticipo_sp_id, e.estado AS anterior, a.estado AS en_sharepoint,
                                   CASE a.estado
                                       WHEN 'En revisión'            THEN 'OBSERVADO_POR_COSTOS'
                                       WHEN 'Rendido a contabilidad' THEN 'CERRADO'
                                       WHEN 'Enviado a costos'       THEN 'EN_COSTOS'
                                   END AS nuevo
                            FROM expediente e
                            JOIN anticipo a ON a.sp_id = e.anticipo_sp_id
                            WHERE a.sp_modified > e.actualizado_en
                              AND (   (a.estado = 'En revisión' AND e.estado <> 'OBSERVADO_POR_COSTOS')
                                   OR (a.estado = 'Rendido a contabilidad' AND e.estado <> 'CERRADO')
                                   OR (a.estado = 'Enviado a costos'
                                       AND e.estado IN ('OBSERVADO_POR_COSTOS', 'CERRADO')))
                        ),
                        movidos AS (
                            UPDATE expediente e
                            SET estado = o.nuevo, actualizado_en = NOW()
                            FROM objetivo o
                            WHERE e.anticipo_sp_id = o.anticipo_sp_id
                            RETURNING e.anticipo_sp_id, o.anterior, o.nuevo, o.en_sharepoint
                        )
                        INSERT INTO expediente_evento (anticipo_sp_id, tipo, estado_anterior,
                                                       estado_nuevo, actor_email, actor_rol, comentario)
                        SELECT m.anticipo_sp_id, 'SINCRONIZACION', m.anterior, m.nuevo, 'sistema', 'SISTEMA',
                               'Estado cambiado en SharePoint a «' || m.en_sharepoint || '»'
                        FROM movidos m
                        """)
                .update();
        if (corregidos > 0) {
            log.info("Expedientes alineados con SharePoint: {}", corregidos);
        }
        return corregidos;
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

    /**
     * Lo que SharePoint deberia estar diciendo cuando el expediente esta en este estado.
     *
     * <p>Se diferencia de {@link #estadoParaSharePoint} en que nunca devuelve nulo para un
     * estado vivo: los intermedios —Mesa de Partes y Contabilidad— no tienen representacion
     * propia, pero eso no significa "no se sabe", significa que para SharePoint el anticipo
     * sigue igual que cuando salio de la rendicion: "Enviado a costos".
     *
     * <p>Hace falta al deshacer. Al revertir un cierre, el expediente vuelve a
     * {@code EN_CONTABILIDAD}, que no se refleja; mirando solo el mapa directo no habia nada
     * que escribir y la lista se quedaba en "Rendido a contabilidad" mientras el expediente
     * decia otra cosa. Justo la discrepancia que deshacer pretende evitar.
     */
    public static String estadoSharePointEfectivo(String estado) {
        String directo = estadoParaSharePoint(estado);
        if (directo != null) {
            return directo;
        }
        return estado == null ? null : ESTADO_EN_SHAREPOINT.get(EN_COSTOS);
    }
}
