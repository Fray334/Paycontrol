package com.dpworld.paycontrol.graph;

import com.dpworld.paycontrol.config.PaycontrolProperties;
import com.fasterxml.jackson.databind.JsonNode;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.util.UriUtils;

/**
 * API REST clasica de SharePoint ({@code _api}), necesaria para dos cosas que Graph no
 * cubre bien en listas:
 * <ul>
 *   <li>adjuntar archivos a un elemento ({@code AttachmentFiles/add});</li>
 *   <li>resolver el identificador interno de una persona ({@code ensureuser}), que es lo
 *       que exigen las columnas Aprobadores y Asignado_a.</li>
 * </ul>
 * Usa un token de audiencia distinta a la de Graph.
 */
@Component
public class SharePointRestClient {

    private static final Logger log = LoggerFactory.getLogger(SharePointRestClient.class);

    /** Caracteres que SharePoint rechaza en el nombre de un adjunto. */
    private static final String CARACTERES_PROHIBIDOS = "~\"#%&*:<>?/\\{|}";
    private static final int MAX_LONGITUD_NOMBRE = 120;

    private final GraphHttp http;
    private final PaycontrolProperties props;

    public SharePointRestClient(GraphHttp http, PaycontrolProperties props) {
        this.http = http;
        this.props = props;
    }

    /**
     * Adjunta un archivo al elemento indicado.
     *
     * @param nombreArchivo nombre propuesto por el usuario; se sanea antes de usarlo
     * @return el nombre finalmente utilizado en SharePoint
     */
    public String adjuntar(long itemId, String nombreArchivo, byte[] contenido) {
        String seguro = sanearNombre(nombreArchivo);
        String listId = props.graph().lists().anticipos();

        String url = props.graph().sites().anticiposWebUrl()
                + "/_api/web/lists(guid'" + listId + "')"
                + "/items(" + itemId + ")"
                + "/AttachmentFiles/add(FileName='" + UriUtils.encodePath(seguro, StandardCharsets.UTF_8) + "')";

        http.postBinary(URI.create(url), contenido, TokenAudience.SHAREPOINT);
        log.info("Adjunto '{}' ({} bytes) agregado al anticipo {}", seguro, contenido.length, itemId);
        return seguro;
    }

    /**
     * Retira un adjunto del elemento.
     *
     * <p>Se usa {@code deleteObject()} en lugar del verbo DELETE porque la REST clasica exige
     * para ese verbo las cabeceras {@code X-HTTP-Method} e {@code IF-MATCH}, y esta forma hace
     * lo mismo con un POST corriente.
     *
     * <p>El nombre identifica al adjunto dentro de su elemento, asi que hay que pasar el que
     * SharePoint guardo —el saneado—, no el que escribio el usuario.
     */
    public void eliminarAdjunto(long itemId, String nombreArchivo) {
        String listId = props.graph().lists().anticipos();

        String url = props.graph().sites().anticiposWebUrl()
                + "/_api/web/lists(guid'" + listId + "')"
                + "/items(" + itemId + ")"
                + "/AttachmentFiles/getByFileName('"
                + UriUtils.encodePath(nombreArchivo, StandardCharsets.UTF_8) + "')/deleteObject()";

        http.postVacio(URI.create(url), TokenAudience.SHAREPOINT);
        log.info("Adjunto '{}' eliminado del anticipo {}", nombreArchivo, itemId);
    }

    /**
     * Adjunto de un elemento de lista.
     *
     * @param rutaServidor ruta relativa al servidor. Es lo unico con lo que se puede recuperar
     *                     el contenido despues, porque el nombre solo identifica dentro del item.
     */
    public record Adjunto(String nombre, String rutaServidor) {
    }

    /**
     * Enumera los adjuntos de un elemento.
     *
     * <p>Hay que preguntarlo elemento por elemento: la API no permite pedir los adjuntos de
     * varios items en una sola llamada, y el campo "Attachments" de la lista es un si/no, no una
     * cantidad. Confundir ese indicador con un contador hace creer que un anticipo con cuatro
     * archivos tiene uno.
     */
    public List<Adjunto> listarAdjuntos(long itemId) {
        String listId = props.graph().lists().anticipos();
        String url = props.graph().sites().anticiposWebUrl()
                + "/_api/web/lists(guid'" + listId + "')/items(" + itemId + ")/AttachmentFiles";

        JsonNode respuesta = http.ejecutar(TokenAudience.SHAREPOINT, token -> http.client().get()
                .uri(URI.create(url))
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .header(HttpHeaders.ACCEPT, "application/json;odata=nometadata")
                .retrieve()
                .body(JsonNode.class));

        List<Adjunto> adjuntos = new ArrayList<>();
        if (respuesta != null && respuesta.has("value")) {
            for (JsonNode n : respuesta.get("value")) {
                String nombre = n.path("FileName").asText(null);
                if (nombre != null && !nombre.isBlank()) {
                    adjuntos.add(new Adjunto(nombre, n.path("ServerRelativeUrl").asText(null)));
                }
            }
        }
        return adjuntos;
    }

    /**
     * Descarga el contenido de un adjunto.
     *
     * <p>Se pide por ruta y no por nombre porque el nombre puede llevar caracteres que hay que
     * escapar dentro de un literal de OData, y ahi cualquier descuido deja de ser un fallo de
     * formato para convertirse en una via de inyeccion.
     */
    public byte[] descargarAdjunto(String rutaServidor) {
        if (rutaServidor == null || rutaServidor.isBlank()) {
            throw new GraphException("El documento no tiene ruta en SharePoint");
        }
        String url = props.graph().sites().anticiposWebUrl()
                + "/_api/web/GetFileByServerRelativePath(decodedurl='"
                + UriUtils.encodeQueryParam(rutaServidor.replace("'", "''"), StandardCharsets.UTF_8)
                + "')/$value";

        return http.ejecutar(TokenAudience.SHAREPOINT, token -> http.client().get()
                .uri(URI.create(url))
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .retrieve()
                .body(byte[].class));
    }

    public record UsuarioSitio(int id, String nombre, String email) {
    }

    /**
     * Lista los usuarios del sitio con su identificador interno y su correo.
     *
     * <p>Es la pieza que permite traducir las columnas de tipo persona: en Graph, un campo
     * como Aprobador_claims solo devuelve {@code ...LookupId}, un numero que por si solo no
     * dice nada. Cruzarlo con esta lista da el correo real, que es justamente lo que el
     * export a CSV pierde (alli la columna sale como nombre para mostrar).
     *
     * @param webUrl URL absoluta del sitio; cada sitio tiene su propia tabla de usuarios
     */
    public List<UsuarioSitio> listarUsuariosDelSitio(String webUrl) {
        String url = webUrl + "/_api/web/siteusers?$select=Id,Title,Email&$top=500";

        JsonNode respuesta = http.ejecutar(TokenAudience.SHAREPOINT, token -> http.client().get()
                .uri(URI.create(url))
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .header(HttpHeaders.ACCEPT, "application/json;odata=nometadata")
                .retrieve()
                .body(JsonNode.class));

        List<UsuarioSitio> usuarios = new ArrayList<>();
        if (respuesta != null && respuesta.has("value")) {
            for (JsonNode n : respuesta.get("value")) {
                String email = n.path("Email").asText("");
                if (email.isBlank()) {
                    // Grupos de SharePoint y cuentas de sistema no tienen correo: se omiten.
                    continue;
                }
                usuarios.add(new UsuarioSitio(
                        n.path("Id").asInt(),
                        n.path("Title").asText(null),
                        email.trim().toLowerCase(Locale.ROOT)));
            }
        }
        log.info("Resueltos {} usuarios con correo en {}", usuarios.size(), webUrl);
        return usuarios;
    }

    /**
     * Devuelve el identificador interno del usuario en el sitio, creandolo si aun no existe.
     * Es el valor que hay que escribir en las columnas de tipo persona, que no aceptan correos.
     */
    public int ensureUser(String email) {
        String url = props.graph().sites().anticiposWebUrl() + "/_api/web/ensureuser";
        Map<String, String> cuerpo = Map.of("logonName", "i:0#.f|membership|" + email.trim());

        JsonNode respuesta = http.ejecutar(TokenAudience.SHAREPOINT, token -> http.client().post()
                .uri(URI.create(url))
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .header(HttpHeaders.ACCEPT, "application/json;odata=nometadata")
                .contentType(MediaType.APPLICATION_JSON)
                .body(cuerpo)
                .retrieve()
                .body(JsonNode.class));

        if (respuesta == null || !respuesta.hasNonNull("Id")) {
            throw new GraphException("SharePoint no pudo resolver el usuario " + email);
        }
        return respuesta.get("Id").asInt();
    }

    /**
     * Sanea el nombre del adjunto.
     *
     * <p>Es un control de seguridad, no una comodidad: el nombre viaja dentro de la ruta de
     * la peticion. Se descarta cualquier componente de directorio y los caracteres que
     * SharePoint prohibe, y se acota la longitud.
     */
    public static String sanearNombre(String original) {
        if (original == null || original.isBlank()) {
            return "documento.pdf";
        }

        // Descarta rutas: se queda solo con el nombre final.
        String base = original.replace('\\', '/');
        int barra = base.lastIndexOf('/');
        if (barra >= 0) {
            base = base.substring(barra + 1);
        }
        base = base.replace("\0", "").trim();

        StringBuilder limpio = new StringBuilder(base.length());
        for (char c : base.toCharArray()) {
            if (c < 32 || CARACTERES_PROHIBIDOS.indexOf(c) >= 0) {
                limpio.append('_');
            } else {
                limpio.append(c);
            }
        }

        String resultado = limpio.toString().replaceAll("\\.{2,}", ".").trim();
        while (resultado.startsWith(".")) {
            resultado = resultado.substring(1);
        }
        if (resultado.isBlank()) {
            resultado = "documento.pdf";
        }

        if (!resultado.toLowerCase(Locale.ROOT).endsWith(".pdf")) {
            int punto = resultado.lastIndexOf('.');
            resultado = (punto > 0 ? resultado.substring(0, punto) : resultado) + ".pdf";
        }

        if (resultado.length() > MAX_LONGITUD_NOMBRE) {
            resultado = resultado.substring(0, MAX_LONGITUD_NOMBRE - 4) + ".pdf";
        }
        return resultado;
    }
}
