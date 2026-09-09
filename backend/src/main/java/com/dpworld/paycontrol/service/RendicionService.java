package com.dpworld.paycontrol.service;

import com.dpworld.paycontrol.domain.Anticipo;
import com.dpworld.paycontrol.domain.Apelacion;
import com.dpworld.paycontrol.domain.Bloqueo;
import com.dpworld.paycontrol.domain.Justificacion;
import com.dpworld.paycontrol.repo.AnticipoRepository;
import com.dpworld.paycontrol.repo.ApelacionRepository;
import com.dpworld.paycontrol.repo.BloqueoRepository;
import com.dpworld.paycontrol.repo.JustificacionRepository;
import com.dpworld.paycontrol.security.AuditService;
import com.dpworld.paycontrol.security.AuthenticatedUser;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Vias alternativas a la rendicion con factura: justificar un anticipo concreto y apelar un
 * bloqueo.
 *
 * <p>Sin ellas, la regla de bloqueo dejaria atrapado a quien tiene un caso legitimo (un
 * proveedor que nunca emitio factura, un pago anulado por el banco). La diferencia entre
 * ambas es el alcance: la justificacion libera un anticipo, la apelacion libera al usuario.
 */
@Service
public class RendicionService {

    private static final Logger log = LoggerFactory.getLogger(RendicionService.class);

    private final JustificacionRepository justificaciones;
    private final ApelacionRepository apelaciones;
    private final BloqueoRepository bloqueos;
    private final AnticipoRepository anticipos;
    private final BloqueoService bloqueoService;
    private final AuditService audit;
    private final IdentidadService identidad;

    public RendicionService(JustificacionRepository justificaciones,
                            ApelacionRepository apelaciones,
                            BloqueoRepository bloqueos,
                            AnticipoRepository anticipos,
                            BloqueoService bloqueoService,
                            AuditService audit,
                            IdentidadService identidad) {
        this.identidad = identidad;
        this.justificaciones = justificaciones;
        this.apelaciones = apelaciones;
        this.bloqueos = bloqueos;
        this.anticipos = anticipos;
        this.bloqueoService = bloqueoService;
        this.audit = audit;
    }

    // ---------------------------------------------------------------------------------
    // Justificaciones (las registra el solicitante)
    // ---------------------------------------------------------------------------------

    @Transactional
    public Justificacion justificar(long anticipoId, String texto, AuthenticatedUser usuario) {
        if (texto == null || texto.trim().length() < 20) {
            throw new ReglaNegocioException("texto",
                    "La justificación debe explicar el motivo con al menos 20 caracteres");
        }
        if (texto.length() > 2000) {
            throw new ReglaNegocioException("texto", "La justificación no puede superar los 2000 caracteres");
        }

        Anticipo anticipo = anticipos.findById(anticipoId)
                .orElseThrow(() -> new ReglaNegocioException("El anticipo indicado no existe"));

        // Mismos titulos que para rendir: quien lo registro, el ejecutivo a cuyo nombre se pidio,
        // y los administradores. Justificar es la alternativa a la factura, no un permiso menor.
        boolean permitido = identidad.puedeRendir(
                anticipo.getEmailUsuario(), anticipo.getSolicitante(), anticipo.getArea(),
                usuario.email(), usuario.isAdmin());
        if (!permitido) {
            audit.denegado(usuario.email(), "JUSTIFICACION_AJENA", "anticipo/" + anticipoId, Map.of());
            throw new ReglaNegocioException(
                    "No puede justificar este anticipo: no lo registro usted ni se pidio a su nombre");
        }
        if (anticipo.isFacturaSubida()) {
            throw new ReglaNegocioException("Este anticipo ya tiene factura y no necesita justificación");
        }
        // Una justificacion viva impide abrir otra sobre el mismo anticipo.
        if (justificaciones.existsByAnticipoSpIdAndEstadoIn(anticipoId,
                List.of(Justificacion.PENDIENTE, Justificacion.ACEPTADA))) {
            throw new ReglaNegocioException("Ya existe una justificación en curso para este anticipo");
        }

        Justificacion justificacion = new Justificacion();
        justificacion.setAnticipoSpId(anticipoId);
        justificacion.setEmailUsuario(usuario.email());
        justificacion.setTexto(texto.trim());
        justificacion = justificaciones.save(justificacion);

        audit.ok(usuario.email(), "JUSTIFICACION_CREADA", "anticipo/" + anticipoId,
                Map.of("justificacion", justificacion.getId()));
        return justificacion;
    }

    public List<Justificacion> misJustificaciones(long anticipoId) {
        return justificaciones.findByAnticipoSpIdOrderByCreadoEnDesc(anticipoId);
    }

    // ---------------------------------------------------------------------------------
    // Apelaciones (las registra el solicitante bloqueado)
    // ---------------------------------------------------------------------------------

    @Transactional
    public Apelacion apelar(String texto, AuthenticatedUser usuario) {
        if (texto == null || texto.trim().length() < 20) {
            throw new ReglaNegocioException("texto",
                    "La apelación debe explicar el motivo con al menos 20 caracteres");
        }
        if (texto.length() > 2000) {
            throw new ReglaNegocioException("texto", "La apelación no puede superar los 2000 caracteres");
        }

        BloqueoService.Estado estado = bloqueoService.evaluar(usuario.email());
        if (!estado.bloqueado()) {
            throw new ReglaNegocioException("No tiene ningún bloqueo activo que apelar");
        }
        if (apelaciones.existsByEmailUsuarioIgnoreCaseAndEstado(usuario.email(), Apelacion.PENDIENTE)) {
            throw new ReglaNegocioException("Ya tiene una apelación pendiente de revisión");
        }

        Apelacion apelacion = new Apelacion();
        apelacion.setEmailUsuario(usuario.email());
        apelacion.setTexto(texto.trim());
        bloqueos.findByEmailUsuarioIgnoreCaseAndActivoTrue(usuario.email()).stream()
                .findFirst()
                .ifPresent(b -> apelacion.setBloqueoId(b.getId()));
        Apelacion guardada = apelaciones.save(apelacion);

        audit.ok(usuario.email(), "APELACION_CREADA", null,
                Map.of("apelacion", guardada.getId(), "pendientes", estado.pendientes()));
        return guardada;
    }

    public List<Apelacion> misApelaciones(AuthenticatedUser usuario) {
        return apelaciones.findByEmailUsuarioIgnoreCaseOrderByCreadoEnDesc(usuario.email());
    }

    // ---------------------------------------------------------------------------------
    // Resolucion (administradores)
    // ---------------------------------------------------------------------------------

    public Page<Justificacion> justificacionesPendientes(int pagina, int tamano) {
        return justificaciones.findByEstadoOrderByCreadoEnAsc(
                Justificacion.PENDIENTE, PageRequest.of(pagina, Math.min(tamano, 100)));
    }

    public Page<Apelacion> apelacionesPendientes(int pagina, int tamano) {
        return apelaciones.findByEstadoOrderByCreadoEnAsc(
                Apelacion.PENDIENTE, PageRequest.of(pagina, Math.min(tamano, 100)));
    }

    @Transactional
    public Justificacion resolverJustificacion(long id, boolean aceptar, String comentario,
                                               AuthenticatedUser admin) {
        Justificacion justificacion = justificaciones.findById(id)
                .orElseThrow(() -> new ReglaNegocioException("La justificación no existe"));
        if (!Justificacion.PENDIENTE.equals(justificacion.getEstado())) {
            throw new ReglaNegocioException("Esta justificación ya fue resuelta");
        }

        justificacion.setEstado(aceptar ? Justificacion.ACEPTADA : Justificacion.RECHAZADA);
        justificacion.setRevisadoPor(admin.email());
        justificacion.setRevisadoEn(Instant.now());
        justificacion.setComentarioRevision(comentario);
        justificaciones.save(justificacion);

        // Aceptarla puede dejar al usuario por debajo del umbral, asi que se reevalua.
        if (aceptar) {
            bloqueoService.levantarBloqueosAutomaticos(justificacion.getEmailUsuario());
        }

        audit.ok(admin.email(), aceptar ? "JUSTIFICACION_ACEPTADA" : "JUSTIFICACION_RECHAZADA",
                "justificacion/" + id, Map.of("usuario", justificacion.getEmailUsuario()));
        return justificacion;
    }

    @Transactional
    public Apelacion resolverApelacion(long id, boolean aprobar, String respuesta, AuthenticatedUser admin) {
        Apelacion apelacion = apelaciones.findById(id)
                .orElseThrow(() -> new ReglaNegocioException("La apelación no existe"));
        if (!Apelacion.PENDIENTE.equals(apelacion.getEstado())) {
            throw new ReglaNegocioException("Esta apelación ya fue resuelta");
        }

        apelacion.setEstado(aprobar ? Apelacion.APROBADA : Apelacion.RECHAZADA);
        apelacion.setResueltoPor(admin.email());
        apelacion.setResueltoEn(Instant.now());
        apelacion.setRespuesta(respuesta);
        apelaciones.save(apelacion);

        if (aprobar) {
            // Aprobarla levanta todos los bloqueos del usuario, incluidos los manuales.
            List<Bloqueo> activos = bloqueos.findByEmailUsuarioIgnoreCaseAndActivoTrue(
                    apelacion.getEmailUsuario());
            for (Bloqueo b : activos) {
                b.setActivo(false);
                b.setResueltoEn(Instant.now());
                b.setResueltoPor(admin.email());
                b.setNotaResolucion("Apelación " + id + " aprobada");
                bloqueos.save(b);
            }
            log.info("Apelacion {} aprobada por {}: se levantaron {} bloqueo(s) de {}",
                    id, admin.email(), activos.size(), apelacion.getEmailUsuario());
        }

        audit.ok(admin.email(), aprobar ? "APELACION_APROBADA" : "APELACION_RECHAZADA",
                "apelacion/" + id, Map.of("usuario", apelacion.getEmailUsuario()));
        return apelacion;
    }

    /**
     * Bloqueo manual. Complementa al automatico para casos que no dependen de la rendicion,
     * por ejemplo una investigacion en curso.
     */
    @Transactional
    public Bloqueo bloquearManualmente(String email, String motivo, AuthenticatedUser admin) {
        Bloqueo bloqueo = new Bloqueo();
        bloqueo.setEmailUsuario(email.toLowerCase(java.util.Locale.ROOT));
        bloqueo.setMotivo(Bloqueo.MOTIVO_MANUAL);
        bloqueo.setNotaResolucion(null);
        Bloqueo guardado = bloqueos.save(bloqueo);

        audit.ok(admin.email(), "BLOQUEO_MANUAL", "usuario/" + email,
                Map.of("motivo", motivo == null ? "" : motivo));
        return guardado;
    }
}
