package com.dpworld.paycontrol.service;

import com.dpworld.paycontrol.domain.Anticipo;
import com.dpworld.paycontrol.graph.SharePointListClient;
import com.dpworld.paycontrol.repo.AnticipoRepository;
import com.dpworld.paycontrol.security.AuditService;
import com.dpworld.paycontrol.security.AuthenticatedUser;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

/**
 * Cierre sin factura del saldo de una particion (fase 6, docs/specs/rendido-parcial.md).
 *
 * <p>Tres vias: con la constancia de devolucion del saldo; el administrador con un motivo; o quien
 * rinde o Costos con un comentario y un documento opcional. <b>Solo para saldos</b>: un anticipo
 * original nunca se cierra asi, se rinde o se responde a Costos como siempre.
 *
 * <p>En SharePoint queda «Aplicado» y nada mas: el motivo y el documento se quedan en PayControl,
 * porque en Observaciones llenarian la columna (decision del 27/09/2026).
 */
@Service
public class CierreSaldoService {

    private static final Logger log = LoggerFactory.getLogger(CierreSaldoService.class);

    static final String APLICADO = "Aplicado";
    private static final Set<String> SITUACIONES_ABIERTAS =
            Set.of(SituacionService.PENDIENTE_FACTURA, SituacionService.PAGO_POR_CONFIRMAR);
    private static final long MAX_BYTES = 15L * 1024 * 1024;

    private final AnticipoRepository anticipos;
    private final SharePointListClient listClient;
    private final ParticionService particiones;
    private final SituacionService situaciones;
    private final ExpedienteService expedientes;
    private final IdentidadService identidad;
    private final BloqueoService bloqueos;
    private final AuditService audit;
    private final JdbcClient jdbc;

    public CierreSaldoService(AnticipoRepository anticipos, SharePointListClient listClient,
                              ParticionService particiones, SituacionService situaciones,
                              ExpedienteService expedientes, IdentidadService identidad, BloqueoService bloqueos,
                              AuditService audit, JdbcClient jdbc) {
        this.anticipos = anticipos;
        this.listClient = listClient;
        this.particiones = particiones;
        this.situaciones = situaciones;
        this.expedientes = expedientes;
        this.identidad = identidad;
        this.bloqueos = bloqueos;
        this.audit = audit;
        this.jdbc = jdbc;
    }

    /** Quien rinde, Costos o un administrador, y solo en un saldo abierto. */
    public boolean puedeCerrar(Anticipo a, AuthenticatedUser usuario) {
        return particiones.esSaldo(a.getSpId())
                && SITUACIONES_ABIERTAS.contains(situaciones.situacionDe(a.getSpId()))
                && (usuario.tieneRol(AuthenticatedUser.Role.COSTOS) || puedeRendir(a, usuario));
    }

    @Transactional
    public void cerrar(long anticipoSpId, String motivo, boolean devolucion, MultipartFile archivo,
                       AuthenticatedUser usuario) {
        Anticipo a = anticipos.findById(anticipoSpId)
                .orElseThrow(() -> new ReglaNegocioException("El anticipo indicado no existe"));
        if (!particiones.esSaldo(anticipoSpId)) {
            throw new ReglaNegocioException("Solo el saldo de una partición se puede cerrar sin factura");
        }
        if (!SITUACIONES_ABIERTAS.contains(situaciones.situacionDe(anticipoSpId))) {
            throw new ReglaNegocioException("Este saldo ya no está pendiente de factura");
        }
        boolean rinde = puedeRendir(a, usuario);
        boolean costos = usuario.tieneRol(AuthenticatedUser.Role.COSTOS);
        if (!rinde && !costos) {
            audit.denegado(usuario.email(), "SALDO_CIERRE_AJENO", "anticipo/" + anticipoSpId, Map.of());
            throw new ReglaNegocioException("Solo quien rinde, Costos o un administrador pueden cerrar este saldo");
        }
        String limpio = motivo == null ? "" : motivo.strip();
        if (limpio.length() < 5) {
            throw new ReglaNegocioException("motivo", "Explique el motivo (al menos 5 caracteres)");
        }
        if (limpio.length() > 1000) {
            throw new ReglaNegocioException("motivo", "El motivo admite hasta 1000 caracteres");
        }
        boolean hayArchivo = archivo != null && !archivo.isEmpty();
        if (devolucion && !hayArchivo) {
            throw new ReglaNegocioException("archivo", "Adjunte la constancia de devolución del saldo");
        }
        boolean esAdmin = usuario.isAdmin() || identidad.administraArea(usuario.email(), a.getArea());
        String via = devolucion ? "DEVOLUCION" : esAdmin ? "ADMINISTRADOR" : "COMENTARIO";
        String etapa = costos && !rinde ? "COSTOS" : "RENDIDOR";
        String estadoAnterior = a.getEstado();

        // SharePoint primero: si falla, no se cambia nada.
        try {
            listClient.actualizarAnticipo(anticipoSpId, Map.of("Estado", APLICADO));
        } catch (Exception e) {
            throw new ReglaNegocioException("No se pudo cerrar el saldo en SharePoint, así que no se cambió nada. "
                    + "Inténtelo de nuevo en unos segundos.");
        }
        a.setEstado(APLICADO);
        anticipos.save(a);

        Long documentoId = hayArchivo ? guardarDocumento(a, archivo, limpio, devolucion, etapa, usuario) : null;
        jdbc.sql("""
                        INSERT INTO cierre_saldo (anticipo_sp_id, via, motivo, documento_id, estado_anterior, cerrado_por)
                        VALUES (:id, :via, :motivo, :doc, :anterior, :por)
                        """)
                .param("id", anticipoSpId).param("via", via).param("motivo", limpio)
                .param("doc", documentoId, java.sql.Types.BIGINT)
                .param("anterior", estadoAnterior, java.sql.Types.VARCHAR)
                .param("por", usuario.email())
                .update();
        expedientes.alAplicarSaldo(anticipoSpId, limpio, usuario, etapa.equals("COSTOS") ? "COSTOS" : "SOLICITANTE");
        if (a.getEmailUsuario() != null) {
            bloqueos.levantarBloqueosAutomaticos(a.getEmailUsuario().toLowerCase(Locale.ROOT));
        }
        audit.ok(usuario.email(), "SALDO_APLICADO", "anticipo/" + anticipoSpId,
                Map.of("via", via, "documento", documentoId == null ? "" : documentoId));
        log.info("Saldo {} cerrado sin factura por {} ({})", anticipoSpId, usuario.email(), via);
    }

    private boolean puedeRendir(Anticipo a, AuthenticatedUser usuario) {
        return identidad.puedeRendir(a.getEmailUsuario(), a.getSolicitante(), a.getArea(), usuario.email(),
                usuario.isAdmin());
    }

    /** El documento se queda en PayControl, no en SharePoint. PDF o imagen, por su firma real. */
    private long guardarDocumento(Anticipo a, MultipartFile archivo, String motivo, boolean devolucion, String etapa,
                                  AuthenticatedUser usuario) {
        if (archivo.getSize() > MAX_BYTES) {
            throw new ReglaNegocioException("archivo", "El archivo supera los 15 MB");
        }
        byte[] contenido;
        try {
            contenido = archivo.getBytes();
        } catch (java.io.IOException e) {
            throw new ReglaNegocioException("archivo", "No se pudo leer el archivo");
        }
        boolean pdf = ExpansorDeFacturas.esPdf(contenido);
        boolean jpg = contenido.length > 3 && (contenido[0] & 0xFF) == 0xFF && (contenido[1] & 0xFF) == 0xD8;
        boolean png = contenido.length > 7 && (contenido[0] & 0xFF) == 0x89 && contenido[1] == 'P';
        if (!pdf && !jpg && !png) {
            throw new ReglaNegocioException("archivo", "El documento debe ser un PDF o una imagen");
        }
        String sha;
        try {
            sha = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(contenido));
        } catch (Exception e) {
            sha = null;
        }
        String nombre = com.dpworld.paycontrol.graph.SharePointRestClient.sanearNombre(
                archivo.getOriginalFilename() == null ? "sustento" : archivo.getOriginalFilename());
        return jdbc.sql("""
                        INSERT INTO documento (anticipo_sp_id, origen, tipo, nombre, content_type, tamano, sha256,
                                               contenido, subido_por, nota, subido_en_etapa)
                        VALUES (:id, 'APLICACION', :tipo, :nombre, :ct, :tamano, :sha, :contenido, :por, :nota, :etapa)
                        RETURNING id
                        """)
                .param("id", a.getSpId())
                .param("tipo", devolucion ? "CONSTANCIA" : "SUSTENTO")
                .param("nombre", nombre)
                .param("ct", pdf ? "application/pdf" : jpg ? "image/jpeg" : "image/png")
                .param("tamano", (long) contenido.length)
                .param("sha", sha, java.sql.Types.VARCHAR)
                .param("contenido", contenido)
                .param("por", usuario.email())
                .param("nota", "Cierre del saldo sin factura: " + motivo)
                .param("etapa", etapa)
                .query(Long.class).single();
    }
}
