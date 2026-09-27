package com.dpworld.paycontrol.service;

import com.dpworld.paycontrol.domain.Anticipo;
import com.dpworld.paycontrol.repo.AnticipoRepository;
import com.dpworld.paycontrol.security.AuditService;
import com.dpworld.paycontrol.security.AuthenticatedUser;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Situacion de un anticipo en el camino aprobacion -> pago -> rendicion -> cierre, y la
 * confirmacion de pago cuando SharePoint no la tiene.
 *
 * <p>La regla vive en la vista {@code v_situacion_anticipo} (V19), no aqui: bloqueo, tablero e
 * historial la leen de la base, y asi no pueden volver a contar cada uno a su manera, que es como
 * el tablero acabo mostrando como deuda anticipos ya rendidos.
 */
@Service
public class SituacionService {

    private static final Logger log = LoggerFactory.getLogger(SituacionService.class);

    public static final String PENDIENTE_FACTURA = "PENDIENTE_FACTURA";
    public static final String PAGO_POR_CONFIRMAR = "PAGO_POR_CONFIRMAR";
    public static final String EN_VALIDACION = "EN_VALIDACION";
    public static final String EN_APROBACION = "EN_APROBACION";
    /** Aprobado, pero contabilidad aun no genero el PDF (V26). */
    public static final String APROBADO = "APROBADO";
    public static final String RECHAZADO = "RECHAZADO";
    public static final String CERRADO = "CERRADO";
    public static final String ANULADO = "ANULADO";

    /** Situaciones en las que no tiene sentido rendir: aun no se pago, o ya termino. */
    public static final Set<String> SIN_RENDICION = Set.of(EN_APROBACION, APROBADO, RECHAZADO, CERRADO, ANULADO);

    private final JdbcClient jdbc;
    private final AnticipoRepository anticipos;
    private final IdentidadService identidad;
    private final AuditService audit;

    public SituacionService(JdbcClient jdbc, AnticipoRepository anticipos, IdentidadService identidad,
                            AuditService audit) {
        this.jdbc = jdbc;
        this.anticipos = anticipos;
        this.identidad = identidad;
        this.audit = audit;
    }

    public String situacionDe(long anticipoSpId) {
        return jdbc.sql("SELECT situacion FROM v_situacion_anticipo WHERE sp_id = :id")
                .param("id", anticipoSpId)
                .query(String.class)
                .optional()
                .orElse(EN_APROBACION);
    }

    /**
     * Confirma que un anticipo se pago.
     *
     * <p>Pueden hacerlo quien lo registro o el ejecutivo a cuyo nombre se pidio —los que saben si
     * les llego el dinero—, el administrador de su area y el administrador general. Desde ese
     * momento, si aun no rindio, cuenta como pendiente de factura y, pasada la gracia, bloquea.
     *
     * <p>Es una de las tres unicas pruebas de pago, con {@code constancia_enviada} y una constancia
     * adjunta. Nada se deduce: ni el silencio ni haber rendido la factura, porque hay anticipos que
     * se pagan despues de enviarla (los «anticipos directos»). Por eso tambien se puede confirmar
     * lo ya rendido mientras no se cierre.
     */
    @Transactional
    public String confirmarPago(long anticipoSpId, AuthenticatedUser usuario, String nota) {
        Anticipo anticipo = anticipos.findById(anticipoSpId)
                .orElseThrow(() -> new ReglaNegocioException("El anticipo indicado no existe"));

        boolean permitido = identidad.puedeRendir(anticipo.getEmailUsuario(), anticipo.getSolicitante(),
                anticipo.getArea(), usuario.email(), usuario.isAdmin());
        if (!permitido) {
            audit.denegado(usuario.email(), "PAGO_CONFIRMACION_AJENA", "anticipo/" + anticipoSpId, Map.of());
            throw new ReglaNegocioException("No puede confirmar el pago de un anticipo que no es suyo ni de su área");
        }
        if (!pagoPorConfirmar(anticipoSpId)) {
            throw new ReglaNegocioException("Este anticipo no tiene el pago pendiente de confirmar");
        }

        registrar(anticipoSpId, "CONFIRMADO", usuario.email(), nota);
        audit.ok(usuario.email(), "PAGO_CONFIRMADO", "anticipo/" + anticipoSpId, Map.of());
        log.info("Pago del anticipo {} confirmado por {}", anticipoSpId, usuario.email());
        return situacionDe(anticipoSpId);
    }

    /** Enviado a contabilidad, sin prueba de pago y sin cerrar; rendido o no (vista, V22). */
    public boolean pagoPorConfirmar(long anticipoSpId) {
        return jdbc.sql("SELECT pago_por_confirmar FROM v_situacion_anticipo WHERE sp_id = :id")
                .param("id", anticipoSpId)
                .query(Boolean.class)
                .optional()
                .orElse(false);
    }

    private void registrar(long anticipoSpId, String tipo, String por, String nota) {
        jdbc.sql("""
                        INSERT INTO confirmacion_pago (anticipo_sp_id, tipo, confirmado_por, nota)
                        VALUES (:id, :tipo, :por, :nota)
                        ON CONFLICT (anticipo_sp_id) DO NOTHING
                        """)
                .param("id", anticipoSpId)
                .param("tipo", tipo)
                .param("por", por, java.sql.Types.VARCHAR)
                .param("nota", nota == null || nota.isBlank() ? null : nota.trim(), java.sql.Types.VARCHAR)
                .update();
    }
}
