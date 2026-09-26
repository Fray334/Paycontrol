package com.dpworld.paycontrol.service;

import com.dpworld.paycontrol.domain.Anticipo;
import com.dpworld.paycontrol.graph.SharePointListClient;
import com.dpworld.paycontrol.graph.SharePointRestClient;
import com.dpworld.paycontrol.repo.AnticipoRepository;
import com.dpworld.paycontrol.security.AuditService;
import com.dpworld.paycontrol.security.AuthenticatedUser;
import com.dpworld.paycontrol.web.dto.SolicitudAnticipoRequest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

/**
 * Envio a Costos de los anticipos directos (docs/specs/anticipo-directo.md).
 *
 * <p>Un anticipo directo nace con la factura ya adjunta y queda «Pendiente». Va a Costos cuando
 * contabilidad genera el PDF ({@code pdf_generado}): solo, en la sincronizacion, o a mano por quien
 * puede rendirlo, que en ese momento puede anadir un comentario y mas archivos (otra factura, la
 * constancia de pago). Antes del PDF no se puede enviar (decision del 26/09/2026).
 *
 * <p>Como en toda rendicion: SharePoint primero —«Enviado a costos»— y despues el espejo y el
 * expediente, que entra en la bandeja de Costos. Desde ahi, el mismo recorrido que cualquier otro.
 */
@Service
public class EnvioDirectoService {

    private static final Logger log = LoggerFactory.getLogger(EnvioDirectoService.class);

    static final String ENVIADO_A_COSTOS = "Enviado a costos";
    private static final String PENDIENTE = "Pendiente";
    private static final int MAX_ARCHIVOS = 10;
    private static final long MAX_BYTES = 15L * 1024 * 1024;

    /** Quien firma el envio automatico en el historial del expediente. */
    private static final AuthenticatedUser SISTEMA = new AuthenticatedUser("sistema", "sistema", "PayControl",
            true, true, Set.of());

    private final AnticipoRepository anticipos;
    private final SharePointListClient listClient;
    private final SharePointRestClient sharePointRest;
    private final ExpedienteService expedientes;
    private final DocumentoService documentos;
    private final IdentidadService identidad;
    private final AuditService audit;
    private final JdbcClient jdbc;

    public EnvioDirectoService(AnticipoRepository anticipos, SharePointListClient listClient,
                               SharePointRestClient sharePointRest, ExpedienteService expedientes,
                               DocumentoService documentos, IdentidadService identidad, AuditService audit,
                               JdbcClient jdbc) {
        this.anticipos = anticipos;
        this.listClient = listClient;
        this.sharePointRest = sharePointRest;
        this.expedientes = expedientes;
        this.documentos = documentos;
        this.identidad = identidad;
        this.audit = audit;
        this.jdbc = jdbc;
    }

    /** Cierto si el anticipo es directo, sigue «Pendiente» y contabilidad ya genero el PDF. */
    public static boolean listoParaCostos(Anticipo a) {
        return SolicitudAnticipoRequest.ANTICIPO_DIRECTO.equals(a.getTipoAnticipo())
                && PENDIENTE.equals(a.getEstado())
                && a.isPdfGenerado();
    }

    // ---------------------------------------------------------------------------------
    // Automatico, tras cada sincronizacion
    // ---------------------------------------------------------------------------------

    /**
     * Envia a Costos los directos que ya tienen PDF. Se llama al final de cada sincronizacion,
     * cuando el espejo acaba de traer el {@code pdf_generado}. Uno que falle se reintenta en la
     * siguiente pasada: sigue «Pendiente» y con PDF.
     *
     * @return cuantos se enviaron
     */
    public int enviarLosListos() {
        List<Long> ids = jdbc.sql("""
                        SELECT sp_id FROM anticipo
                        WHERE tipo_anticipo = :directo AND estado = :pendiente AND pdf_generado
                        ORDER BY sp_id
                        """)
                .param("directo", SolicitudAnticipoRequest.ANTICIPO_DIRECTO)
                .param("pendiente", PENDIENTE)
                .query(Long.class).list();
        int enviados = 0;
        for (long id : ids) {
            try {
                Anticipo a = anticipos.findById(id).orElse(null);
                if (a == null || !listoParaCostos(a)) {
                    continue;
                }
                enviar(a, "Enviado a Costos automáticamente al generarse el PDF en contabilidad", List.of(), SISTEMA);
                enviados++;
            } catch (Exception e) {
                log.warn("No se pudo enviar a Costos el anticipo directo {}: {}", id, e.getMessage());
            }
        }
        if (enviados > 0) {
            log.info("Anticipos directos enviados a Costos al generarse el PDF: {}", enviados);
        }
        return enviados;
    }

    // ---------------------------------------------------------------------------------
    // A mano, desde Historial
    // ---------------------------------------------------------------------------------

    public void enviarAMano(long anticipoSpId, String comentario, List<MultipartFile> archivos,
                            AuthenticatedUser usuario) {
        Anticipo a = anticipos.findById(anticipoSpId)
                .orElseThrow(() -> new ReglaNegocioException("El anticipo indicado no existe"));
        if (!identidad.puedeRendir(a.getEmailUsuario(), a.getSolicitante(), a.getArea(), usuario.email(),
                usuario.isAdmin())) {
            audit.denegado(usuario.email(), "DIRECTO_ENVIO_AJENO", "anticipo/" + anticipoSpId, Map.of());
            throw new ReglaNegocioException("Solo quien lo registró, su ejecutivo o un administrador pueden enviarlo");
        }
        if (!SolicitudAnticipoRequest.ANTICIPO_DIRECTO.equals(a.getTipoAnticipo())) {
            throw new ReglaNegocioException("Solo los anticipos directos se envían a Costos así");
        }
        if (!PENDIENTE.equals(a.getEstado())) {
            throw new ReglaNegocioException("Este anticipo ya no está pendiente («" + a.getEstado() + "»)");
        }
        if (!a.isPdfGenerado()) {
            throw new ReglaNegocioException("Todavía no se puede enviar: contabilidad aún no generó el PDF");
        }
        String limpio = comentario == null ? "" : comentario.strip();
        if (limpio.length() < 5) {
            throw new ReglaNegocioException("comentario", "Escriba un comentario para Costos (al menos 5 caracteres)");
        }
        if (limpio.length() > 1000) {
            throw new ReglaNegocioException("comentario", "El comentario admite hasta 1000 caracteres");
        }
        enviar(a, limpio, leerArchivos(archivos), usuario);
    }

    // ---------------------------------------------------------------------------------
    // Interno
    // ---------------------------------------------------------------------------------

    private record Archivo(String nombre, byte[] contenido) {
    }

    private void enviar(Anticipo a, String comentario, List<Archivo> extra, AuthenticatedUser usuario) {
        long id = a.getSpId();
        // Los adjuntos primero: si fallan, no se ha movido nada y el envio se puede repetir.
        for (Archivo f : extra) {
            sharePointRest.adjuntar(id, f.nombre(), f.contenido());
        }
        String observaciones = (a.getObservaciones() == null || a.getObservaciones().isBlank() ? ""
                : a.getObservaciones() + "\n") + "A Costos: " + comentario;
        if (observaciones.length() > 2000) {
            observaciones = observaciones.substring(observaciones.length() - 2000);
        }
        Map<String, Object> campos = new HashMap<>();
        campos.put("Estado", ENVIADO_A_COSTOS);
        campos.put("Observaciones", observaciones);
        listClient.actualizarAnticipo(id, campos);

        a.setEstado(ENVIADO_A_COSTOS);
        a.setObservaciones(observaciones);
        anticipos.save(a);
        expedientes.alRendirFactura(id, usuario, comentario);
        if (!extra.isEmpty()) {
            try {
                documentos.repasarCatalogo(id);
            } catch (Exception e) {
                log.warn("No se pudo catalogar los adjuntos nuevos del anticipo {}: {}", id, e.getMessage());
            }
        }
        audit.ok(usuario.email(), "DIRECTO_ENVIADO_A_COSTOS", "anticipo/" + id,
                Map.of("automatico", usuario == SISTEMA, "archivos", extra.size()));
    }

    /**
     * Archivos opcionales del envio a mano: otra factura o la constancia de pago. PDF, imagen o
     * ZIP, comprobado por la firma del archivo y no por su extension, que la pone el cliente.
     */
    private static List<Archivo> leerArchivos(List<MultipartFile> archivos) {
        List<Archivo> lista = new ArrayList<>();
        if (archivos == null) {
            return lista;
        }
        if (archivos.size() > MAX_ARCHIVOS) {
            throw new ReglaNegocioException("Puede adjuntar como máximo " + MAX_ARCHIVOS + " archivos");
        }
        for (MultipartFile f : archivos) {
            if (f.isEmpty()) {
                continue;
            }
            if (f.getSize() > MAX_BYTES) {
                throw new ReglaNegocioException("«" + f.getOriginalFilename() + "» supera los 15 MB");
            }
            byte[] contenido;
            try {
                contenido = f.getBytes();
            } catch (java.io.IOException e) {
                throw new ReglaNegocioException("No se pudo leer «" + f.getOriginalFilename() + "»");
            }
            if (!firmaAdmitida(contenido)) {
                throw new ReglaNegocioException("«" + f.getOriginalFilename() + "» no es un PDF, una imagen ni un ZIP");
            }
            lista.add(new Archivo(SharePointRestClient.sanearNombre(
                    f.getOriginalFilename() == null ? "adjunto" : f.getOriginalFilename()), contenido));
        }
        return lista;
    }

    private static boolean firmaAdmitida(byte[] b) {
        return ExpansorDeFacturas.esPdf(b) || ExpansorDeFacturas.esZip(b)
                || (b.length > 3 && (b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xD8)           // JPEG
                || (b.length > 7 && (b[0] & 0xFF) == 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G'); // PNG
    }
}
