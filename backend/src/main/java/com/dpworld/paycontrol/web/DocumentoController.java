package com.dpworld.paycontrol.web;

import com.dpworld.paycontrol.security.AuthenticatedUser;
import com.dpworld.paycontrol.service.DocumentoService;
import jakarta.validation.constraints.Size;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * Documentos de un anticipo: los adjuntos replicados de SharePoint y los propios del flujo.
 *
 * <p>El contenido se sirve siempre desde aqui, nunca como enlace al sitio. Un enlace delegaria
 * el permiso en SharePoint, cuyo reparto de accesos es distinto del de esta aplicacion y no
 * distingue entre quien rindio, el ejecutivo a cuyo nombre se pidio y las areas del flujo.
 */
@RestController
@RequestMapping("/api/v1/anticipos/{anticipoId}/documentos")
@Validated
public class DocumentoController {

    private final DocumentoService documentos;

    public DocumentoController(DocumentoService documentos) {
        this.documentos = documentos;
    }

    @GetMapping
    public List<DocumentoService.Documento> listar(
            @PathVariable long anticipoId,
            @AuthenticationPrincipal AuthenticatedUser usuario) {
        return documentos.listar(anticipoId, usuario);
    }

    /**
     * Contenido del documento.
     *
     * @param descargar {@code true} fuerza la descarga; con {@code false} el navegador muestra
     *                  el PDF en el visor, que es lo que necesita Costos para revisarlo sin
     *                  guardar copias sueltas en su equipo.
     */
    @GetMapping("/{documentoId}/contenido")
    public ResponseEntity<byte[]> contenido(
            @PathVariable long anticipoId,
            @PathVariable long documentoId,
            @RequestParam(defaultValue = "false") boolean descargar,
            @AuthenticationPrincipal AuthenticatedUser usuario) {

        DocumentoService.Contenido c = documentos.contenido(documentoId, usuario);

        // El nombre puede llevar tildes y espacios: sin codificar rompe la cabecera.
        ContentDisposition disposicion = ContentDisposition
                .builder(descargar ? "attachment" : "inline")
                .filename(URLEncoder.encode(c.nombre(), StandardCharsets.UTF_8).replace("+", "%20"))
                .build();

        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(c.contentType()))
                .header(HttpHeaders.CONTENT_DISPOSITION, disposicion.toString())
                // Es contenido privado: que no lo guarde ninguna cache compartida.
                .header(HttpHeaders.CACHE_CONTROL, "private, max-age=300")
                .body(c.bytes());
    }

    /** Retira un documento. Solo mientras el expediente siga en manos de quien lo retira. */
    @DeleteMapping("/{documentoId}")
    public ResponseEntity<Void> eliminar(@PathVariable long anticipoId,
                                         @PathVariable long documentoId,
                                         @AuthenticationPrincipal AuthenticatedUser usuario) {
        documentos.eliminar(documentoId, usuario);
        return ResponseEntity.noContent().build();
    }

    /** Sube un documento propio del flujo: acta, orden de compra o sustento de subsanacion. */
    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public DocumentoService.Documento subir(
            @PathVariable long anticipoId,
            @RequestParam("archivo") MultipartFile archivo,
            @RequestParam(defaultValue = "OTRO") String tipo,
            @RequestParam(required = false) @Size(max = 500) String nota,
            @AuthenticationPrincipal AuthenticatedUser usuario) {
        return documentos.subir(anticipoId, tipo, nota, archivo, usuario);
    }
}
