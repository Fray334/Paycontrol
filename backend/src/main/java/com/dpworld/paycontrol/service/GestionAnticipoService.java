package com.dpworld.paycontrol.service;

import com.dpworld.paycontrol.domain.Anticipo;
import com.dpworld.paycontrol.graph.SharePointListClient;
import com.dpworld.paycontrol.repo.AnticipoRepository;
import com.dpworld.paycontrol.security.AuditService;
import com.dpworld.paycontrol.security.AuthenticatedUser;
import java.util.HashMap;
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
 * Anular y reasignar anticipos (fase 5, punto 4 de las observaciones del 22/09/2026).
 *
 * <p>Solo el administrador general y el administrador del area del anticipo: son decisiones sobre
 * la deuda de otra persona, y un ejecutivo que pudiera anular o pasar a otro sus pendientes podria
 * librarse del bloqueo por su cuenta.
 *
 * <p>Como en todo cambio de estado, se escribe <b>primero en SharePoint</b>, que es la fuente de
 * verdad y lo que sigue leyendo la Power App; si falla, no se toca nada mas. Despues el espejo, el
 * expediente y la tabla de la operacion, que queda aunque el anticipo no tuviera expediente.
 */
@Service
public class GestionAnticipoService {

    private static final Logger log = LoggerFactory.getLogger(GestionAnticipoService.class);

    static final String ANULADO = "Anulado";
    /** Ya cerrados en contabilidad: anularlos o cambiarles el responsable no tiene sentido. */
    private static final Set<String> CERRADOS = Set.of("Rendido a contabilidad", "Aplicado");
    static final int MINUTOS_PARA_DESHACER = 5;
    private static final int MOTIVO_MINIMO = 5;

    public record Opciones(boolean puedeAnular, String motivoNoAnulable, boolean puedeReasignar,
                           String solicitanteActual, List<String> ejecutivos) {
    }

    private final AnticipoRepository anticipos;
    private final SharePointListClient listClient;
    private final ExpedienteService expedientes;
    private final IdentidadService identidad;
    private final BloqueoService bloqueos;
    private final AuditService audit;
    private final JdbcClient jdbc;

    public GestionAnticipoService(AnticipoRepository anticipos, SharePointListClient listClient,
                                  ExpedienteService expedientes, IdentidadService identidad,
                                  BloqueoService bloqueos, AuditService audit, JdbcClient jdbc) {
        this.anticipos = anticipos;
        this.listClient = listClient;
        this.expedientes = expedientes;
        this.identidad = identidad;
        this.bloqueos = bloqueos;
        this.audit = audit;
        this.jdbc = jdbc;
    }

    /** Cierto para el administrador general y para el del area del anticipo. */
    public boolean puedeGestionar(Anticipo a, AuthenticatedUser usuario) {
        return usuario.isAdmin() || identidad.administraArea(usuario.email(), a.getArea());
    }

    public Opciones opciones(long anticipoSpId, AuthenticatedUser usuario) {
        Anticipo a = cargarGestionable(anticipoSpId, usuario);
        String noAnulable = motivoNoModificable(a);
        return new Opciones(noAnulable == null, noAnulable, noAnulable == null, a.getSolicitante(),
                ejecutivosPara(a));
    }

    // ---------------------------------------------------------------------------------
    // Anular
    // ---------------------------------------------------------------------------------

    @Transactional
    public void anular(long anticipoSpId, String motivo, AuthenticatedUser usuario) {
        Anticipo a = cargarGestionable(anticipoSpId, usuario);
        String motivoLimpio = exigirMotivo(motivo);
        String noAnulable = motivoNoModificable(a);
        if (noAnulable != null) {
            throw new ReglaNegocioException(noAnulable);
        }
        String estadoAnterior = a.getEstado();

        escribirEnSharePoint(anticipoSpId, "Estado", ANULADO, "anular");
        a.setEstado(ANULADO);
        anticipos.save(a);

        String expedienteAnterior = expedientes.alAnular(anticipoSpId, motivoLimpio, usuario);
        jdbc.sql("""
                        INSERT INTO anulacion (anticipo_sp_id, estado_sp_anterior, expediente_anterior, motivo, anulado_por)
                        VALUES (:id, :estado, :expediente, :motivo, :por)
                        """)
                .param("id", anticipoSpId)
                .param("estado", estadoAnterior, java.sql.Types.VARCHAR)
                .param("expediente", expedienteAnterior, java.sql.Types.VARCHAR)
                .param("motivo", motivoLimpio)
                .param("por", usuario.email())
                .update();

        // Un anulado deja de ser deuda: si era lo que bloqueaba a alguien, se levanta ya.
        levantarBloqueos(a);
        audit.ok(usuario.email(), "ANTICIPO_ANULADO", "anticipo/" + anticipoSpId,
                Map.of("estadoAnterior", String.valueOf(estadoAnterior), "motivo", motivoLimpio));
        log.info("Anticipo {} anulado por {} (estaba «{}»)", anticipoSpId, usuario.email(), estadoAnterior);
    }

    /** Segundos que quedan para deshacer la ultima anulacion; 0 si ya no se puede. */
    public long segundosParaDeshacer(long anticipoSpId) {
        return jdbc.sql("""
                        SELECT GREATEST(0, EXTRACT(EPOCH FROM (anulado_en + make_interval(mins => :min) - NOW())))::bigint
                        FROM anulacion
                        WHERE anticipo_sp_id = :id AND deshecho_en IS NULL
                        ORDER BY anulado_en DESC LIMIT 1
                        """)
                .param("id", anticipoSpId)
                .param("min", MINUTOS_PARA_DESHACER)
                .query(Long.class).optional().orElse(0L);
    }

    /**
     * Deshace una anulacion dentro de los 5 minutos: SharePoint vuelve al Estado que tenia y el
     * expediente a donde estaba. La anulacion no se borra; queda marcada como deshecha.
     */
    @Transactional
    public void deshacerAnulacion(long anticipoSpId, AuthenticatedUser usuario) {
        Anticipo a = cargarGestionable(anticipoSpId, usuario);
        record Ultima(long id, String estado, String expediente) {
        }
        Ultima u = jdbc.sql("""
                        SELECT id, estado_sp_anterior, expediente_anterior FROM anulacion
                        WHERE anticipo_sp_id = :id AND deshecho_en IS NULL
                          AND anulado_en > NOW() - make_interval(mins => :min)
                        ORDER BY anulado_en DESC LIMIT 1
                        """)
                .param("id", anticipoSpId)
                .param("min", MINUTOS_PARA_DESHACER)
                .query((rs, n) -> new Ultima(rs.getLong("id"), rs.getString("estado_sp_anterior"),
                        rs.getString("expediente_anterior")))
                .optional()
                .orElseThrow(() -> new ReglaNegocioException("No hay una anulación que deshacer: ya se deshizo o "
                        + "pasaron más de " + MINUTOS_PARA_DESHACER + " minutos"));
        if (!ANULADO.equals(a.getEstado())) {
            // Alguien lo cambio en SharePoint mientras tanto: devolverle el estado viejo pisaria eso.
            throw new ReglaNegocioException("El anticipo ya no está anulado («" + a.getEstado()
                    + "»): alguien lo cambió después y no se deshace para no pisarlo");
        }

        escribirEnSharePoint(anticipoSpId, "Estado", u.estado(), "deshacer la anulación de");
        a.setEstado(u.estado());
        anticipos.save(a);
        expedientes.alDeshacerAnulacion(anticipoSpId, u.expediente(), usuario);
        jdbc.sql("UPDATE anulacion SET deshecho_por = :por, deshecho_en = NOW() WHERE id = :id")
                .param("por", usuario.email())
                .param("id", u.id())
                .update();

        audit.ok(usuario.email(), "ANULACION_DESHECHA", "anticipo/" + anticipoSpId,
                Map.of("estado", String.valueOf(u.estado())));
        log.info("Anulacion del anticipo {} deshecha por {}", anticipoSpId, usuario.email());
    }

    // ---------------------------------------------------------------------------------
    // Reasignar
    // ---------------------------------------------------------------------------------

    /**
     * Cambia el Solicitante: la responsabilidad de rendir pasa a otro ejecutivo, y con ella el
     * bloqueo y las cifras del tablero, que salen de ese campo. Quien lo registro no cambia.
     */
    @Transactional
    public void reasignar(long anticipoSpId, String nuevoSolicitante, String motivo, AuthenticatedUser usuario) {
        Anticipo a = cargarGestionable(anticipoSpId, usuario);
        String motivoLimpio = exigirMotivo(motivo);
        String noModificable = motivoNoModificable(a);
        if (noModificable != null) {
            throw new ReglaNegocioException(noModificable.replace("anular", "reasignar"));
        }
        String nuevo = nuevoSolicitante == null ? "" : nuevoSolicitante.trim();
        // Solo nombres del catalogo de ejecutivos: el Solicitante es texto libre en SharePoint, y un
        // nombre mal escrito dejaria el anticipo sin nadie que pueda rendirlo.
        String elegido = ejecutivosPara(a).stream().filter(n -> n.equalsIgnoreCase(nuevo)).findFirst()
                .orElseThrow(() -> new ReglaNegocioException("solicitante",
                        "Elija un ejecutivo activo de la lista"));
        String anterior = a.getSolicitante();
        if (elegido.equalsIgnoreCase(anterior == null ? "" : anterior.trim())) {
            throw new ReglaNegocioException("solicitante", "El anticipo ya está a nombre de " + elegido);
        }

        escribirEnSharePoint(anticipoSpId, "Solicitante", elegido, "reasignar");
        a.setSolicitante(elegido);
        anticipos.save(a);

        jdbc.sql("""
                        INSERT INTO reasignacion (anticipo_sp_id, solicitante_anterior, solicitante_nuevo, motivo,
                                                  reasignado_por)
                        VALUES (:id, :anterior, :nuevo, :motivo, :por)
                        """)
                .param("id", anticipoSpId)
                .param("anterior", anterior, java.sql.Types.VARCHAR)
                .param("nuevo", elegido)
                .param("motivo", motivoLimpio)
                .param("por", usuario.email())
                .update();
        expedientes.anotarReasignacion(anticipoSpId,
                "Reasignado de " + (anterior == null ? "—" : anterior) + " a " + elegido + ": " + motivoLimpio, usuario);

        // Quien deja de ser responsable puede quedar libre; quien lo recibe se evalua al registrar.
        levantarBloqueos(a);
        audit.ok(usuario.email(), "ANTICIPO_REASIGNADO", "anticipo/" + anticipoSpId,
                Map.of("de", String.valueOf(anterior), "a", elegido, "motivo", motivoLimpio));
        log.info("Anticipo {} reasignado de «{}» a «{}» por {}", anticipoSpId, anterior, elegido, usuario.email());
    }

    // ---------------------------------------------------------------------------------
    // Interno
    // ---------------------------------------------------------------------------------

    private Anticipo cargarGestionable(long anticipoSpId, AuthenticatedUser usuario) {
        Anticipo a = anticipos.findById(anticipoSpId)
                .orElseThrow(() -> new ReglaNegocioException("El anticipo indicado no existe"));
        if (!puedeGestionar(a, usuario)) {
            audit.denegado(usuario.email(), "ANTICIPO_GESTION_AJENA", "anticipo/" + anticipoSpId, Map.of());
            throw new ReglaNegocioException(
                    "Solo el administrador general o el administrador del área pueden anular o reasignar");
        }
        return a;
    }

    /** Por que no se puede anular ni reasignar; nulo si se puede. */
    private static String motivoNoModificable(Anticipo a) {
        if (ANULADO.equalsIgnoreCase(String.valueOf(a.getEstado()))) {
            return "El anticipo ya está anulado";
        }
        if (a.getEstado() != null && CERRADOS.contains(a.getEstado())) {
            return "El anticipo ya está cerrado («" + a.getEstado() + "»): no se puede anular";
        }
        return null;
    }

    private static String exigirMotivo(String motivo) {
        String limpio = motivo == null ? "" : motivo.trim();
        if (limpio.length() < MOTIVO_MINIMO) {
            throw new ReglaNegocioException("motivo", "Explique el motivo (al menos " + MOTIVO_MINIMO + " caracteres)");
        }
        if (limpio.length() > 500) {
            throw new ReglaNegocioException("motivo", "El motivo no puede pasar de 500 caracteres");
        }
        return limpio;
    }

    /**
     * Ejecutivos a los que se puede pasar el anticipo: los activos de su cadena de aprobacion, que
     * es como se agrupan en el catalogo. Si el area no esta en el catalogo, todos los activos.
     */
    private List<String> ejecutivosPara(Anticipo a) {
        List<String> delArea = jdbc.sql("""
                        SELECT DISTINCT e.nombre FROM ejecutivo e
                        JOIN area ar ON ar.clave_aprobacion = e.area_clave AND ar.activo
                        WHERE e.activo AND UPPER(TRIM(ar.etiqueta)) = UPPER(TRIM(:area))
                        ORDER BY e.nombre
                        """)
                .param("area", a.getArea() == null ? "" : a.getArea())
                .query(String.class).list();
        if (!delArea.isEmpty()) {
            return delArea;
        }
        return jdbc.sql("SELECT DISTINCT nombre FROM ejecutivo WHERE activo ORDER BY nombre")
                .query(String.class).list();
    }

    private void escribirEnSharePoint(long anticipoSpId, String campo, String valor, String accion) {
        Map<String, Object> campos = new HashMap<>();
        campos.put(campo, valor);
        try {
            listClient.actualizarAnticipo(anticipoSpId, campos);
        } catch (Exception e) {
            log.warn("No se pudo {} el anticipo {} en SharePoint: {}", accion, anticipoSpId, e.getMessage());
            throw new ReglaNegocioException("No se pudo " + accion + " el anticipo en SharePoint, así que no se "
                    + "cambió nada. Inténtelo de nuevo en unos segundos.");
        }
    }

    private void levantarBloqueos(Anticipo a) {
        if (a.getEmailUsuario() != null && !a.getEmailUsuario().isBlank()) {
            try {
                bloqueos.levantarBloqueosAutomaticos(a.getEmailUsuario().toLowerCase(Locale.ROOT));
            } catch (Exception e) {
                log.warn("No se pudieron revisar los bloqueos de {}: {}", a.getEmailUsuario(), e.getMessage());
            }
        }
    }
}
