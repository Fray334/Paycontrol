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

    /** Identificador de usuario en el sitio -> claim; cadena vacia si el sitio no lo resuelve. */
    private final java.util.concurrent.ConcurrentHashMap<Long, String> loginPorId =
            new java.util.concurrent.ConcurrentHashMap<>();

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

    // ---------------------------------------------------------------------------------
    // Cualquier lista del sitio de anticipos: la de trabajo o Historico_Anticipos
    // ---------------------------------------------------------------------------------

    private String baseLista(String listId) {
        return props.graph().sites().anticiposWebUrl() + "/_api/web/lists(guid'" + listId + "')";
    }

    private JsonNode leer(String url) {
        return http.ejecutar(TokenAudience.SHAREPOINT, token -> http.client().get()
                .uri(URI.create(url))
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .header(HttpHeaders.ACCEPT, "application/json;odata=nometadata")
                .retrieve()
                .body(JsonNode.class));
    }

    /** Resultado de un campo en {@link #validarYActualizar}. */
    public record ResultadoCampo(String campo, boolean error, String mensaje) {
    }

    /**
     * {@code ValidateUpdateListItem}: la unica via de la API que deja fijar Created, Modified,
     * Author y Editor, que para Graph son de solo lectura.
     *
     * <p>No lanza excepcion si un campo concreto no se acepta: SharePoint responde 200 y marca ese
     * campo con {@code HasException}. Por eso se devuelve el resultado campo a campo.
     *
     * @param valores         nombre interno → valor en el formato de texto que espera SharePoint
     *                        (personas como {@code [{'Key':'i:0#.f|membership|correo'}]})
     * @param sinVersionNueva {@code bNewDocumentUpdate}: true sobrescribe la version actual en vez
     *                        de crear otra
     */
    public List<ResultadoCampo> validarYActualizar(String listId, long itemId, java.util.Map<String, String> valores,
                                                   boolean sinVersionNueva) {
        List<java.util.Map<String, String>> formValues = new ArrayList<>();
        valores.forEach((campo, valor) -> formValues.add(java.util.Map.of(
                "FieldName", campo, "FieldValue", valor == null ? "" : valor)));
        URI url = URI.create(baseLista(listId) + "/items(" + itemId + ")/ValidateUpdateListItem");
        JsonNode respuesta = http.post(url,
                java.util.Map.of("formValues", formValues, "bNewDocumentUpdate", sinVersionNueva),
                TokenAudience.SHAREPOINT);

        List<ResultadoCampo> resultado = new ArrayList<>();
        JsonNode filas = respuesta == null ? null : respuesta.path("value");
        if (filas != null && filas.isArray()) {
            for (JsonNode n : filas) {
                resultado.add(new ResultadoCampo(n.path("FieldName").asText(),
                        n.path("HasException").asBoolean(false), n.path("ErrorMessage").asText(null)));
            }
        }
        return resultado;
    }

    /** Historial de versiones de un elemento, de la mas reciente a la mas antigua. */
    public JsonNode versiones(String listId, long itemId) {
        return leer(baseLista(listId) + "/items(" + itemId + ")/versions");
    }

    /**
     * Adjunta un archivo conservando su nombre original. A diferencia de {@link #adjuntar}, no lo
     * sanea: en una migracion el nombre tiene que quedar igual que en el origen.
     */
    public String adjuntarEn(String listId, long itemId, String nombreArchivo, byte[] contenido) {
        String url = baseLista(listId) + "/items(" + itemId + ")/AttachmentFiles/add(FileName='"
                + UriUtils.encodePath(nombreArchivo.replace("'", "''"), StandardCharsets.UTF_8) + "')";
        http.postBinary(URI.create(url), contenido, TokenAudience.SHAREPOINT);
        return nombreArchivo;
    }

    public List<Adjunto> listarAdjuntosDe(String listId, long itemId) {
        JsonNode respuesta = leer(baseLista(listId) + "/items(" + itemId + ")/AttachmentFiles");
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

    /** Envia el elemento a la papelera de reciclaje del sitio (recuperable 93 dias). */
    public void reciclar(String listId, long itemId) {
        http.postVacio(URI.create(baseLista(listId) + "/items(" + itemId + ")/recycle()"), TokenAudience.SHAREPOINT);
    }

    /** Tamano en bytes de un archivo, por su ruta de servidor. */
    public long tamanoArchivo(String rutaServidor) {
        String url = props.graph().sites().anticiposWebUrl()
                + "/_api/web/GetFileByServerRelativePath(decodedurl='"
                + UriUtils.encodeQueryParam(rutaServidor.replace("'", "''"), StandardCharsets.UTF_8)
                + "')?$select=Length";
        return leer(url).path("Length").asLong(-1);
    }

    /**
     * Borra una version de un elemento. Se prueba primero {@code deleteObject()} sobre la version y,
     * si esa forma no esta disponible, {@code DeleteByID} sobre la coleccion.
     */
    public void eliminarVersion(String listId, long itemId, long versionId) {
        try {
            http.postVacio(URI.create(baseLista(listId) + "/items(" + itemId + ")/versions(" + versionId + ")/deleteObject()"),
                    TokenAudience.SHAREPOINT);
        } catch (GraphException e) {
            http.postVacio(URI.create(baseLista(listId) + "/items(" + itemId + ")/versions/DeleteByID(" + versionId + ")"),
                    TokenAudience.SHAREPOINT);
        }
    }

    /** Numero de versiones de un elemento, sin traer sus campos. */
    public int contarVersiones(String listId, long itemId) {
        return leer(baseLista(listId) + "/items(" + itemId + ")/versions?$select=VersionLabel").path("value").size();
    }

    public JsonNode propiedadesLista(String listId, String select) {
        return leer(baseLista(listId) + "?$select=" + select);
    }

    /**
     * Cambia propiedades de la lista (p. ej. {@code MajorVersionLimit}). La REST clasica actualiza
     * con MERGE sobre un POST; {@code IF-MATCH: *} evita tener que leer antes el etag.
     */
    public void actualizarLista(String listId, java.util.Map<String, Object> propiedades) {
        http.ejecutar(TokenAudience.SHAREPOINT, token -> {
            http.client().post()
                    .uri(URI.create(baseLista(listId)))
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                    .header(HttpHeaders.ACCEPT, "application/json;odata=nometadata")
                    .header("X-HTTP-Method", "MERGE")
                    .header(HttpHeaders.IF_MATCH, "*")
                    .contentType(org.springframework.http.MediaType.parseMediaType("application/json;odata=nometadata"))
                    .body(propiedades)
                    .retrieve()
                    .toBodilessEntity();
            return null;
        });
    }

    /** Idioma y zona horaria del sitio: ValidateUpdateListItem interpreta las fechas con ellos. */
    public JsonNode configuracionRegional() {
        return leer(props.graph().sites().anticiposWebUrl()
                + "/_api/web/RegionalSettings?$select=LocaleId,Time24,TimeZone&$expand=TimeZone");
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
     * Nombre de inicio de sesion (claim) del usuario que tiene ese identificador en el sitio.
     *
     * <p>Hace falta para escribir personas que ya no estan en la empresa: el correo que guarda
     * SharePoint en el historial (por ejemplo {@code Luis.Ponce@dpworld.com}) no siempre coincide
     * con el claim ({@code i:0#.f|membership|lponce@pe.dpworld.com}), y el de quien causo baja ya
     * no lo resuelve el selector de personas por ninguno de los dos. El identificador, en cambio,
     * sigue existiendo en la lista de usuarios del sitio.
     *
     * <p>Se memoriza porque una migracion repite las mismas personas en cada version.
     *
     * @return el claim, o nulo si el sitio ya no sabe quien es ese identificador
     */
    public String loginDeUsuario(long idEnSitio) {
        return loginPorId.computeIfAbsent(idEnSitio, id -> {
            String url = props.graph().sites().anticiposWebUrl()
                    + "/_api/web/getUserById(" + id + ")?$select=Id,LoginName,Title,Email";
            try {
                String login = leer(url).path("LoginName").asText("");
                return login.isBlank() ? "" : login;
            } catch (RuntimeException e) {
                log.warn("El sitio no resuelve al usuario {}: {}", id, e.getMessage());
                return "";
            }
        }).isBlank() ? null : loginPorId.get(idEnSitio);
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
