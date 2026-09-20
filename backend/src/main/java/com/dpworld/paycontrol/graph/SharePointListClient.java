package com.dpworld.paycontrol.graph;

import com.dpworld.paycontrol.config.PaycontrolProperties;
import com.fasterxml.jackson.databind.JsonNode;
import java.net.URI;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * Operaciones sobre las listas de SharePoint a traves de Microsoft Graph.
 *
 * <p>Equivale a las peticiones "Anadir un item", "Editar un item" y "Listar items" de la
 * coleccion de Postman, y sustituye a las acciones Create_item / Update_item / Get_items de
 * los flujos de Power Automate.
 */
@Component
public class SharePointListClient {

    private static final Logger log = LoggerFactory.getLogger(SharePointListClient.class);

    private final GraphHttp http;
    private final PaycontrolProperties props;

    public SharePointListClient(GraphHttp http, PaycontrolProperties props) {
        this.http = http;
        this.props = props;
    }

    // ---------------------------------------------------------------------------------
    // Lista de anticipos
    // ---------------------------------------------------------------------------------

    /**
     * Crea el elemento y devuelve el ID que asigna SharePoint. Ese ID es la clave de todo
     * lo que viene despues: codigo de anticipo, adjuntos y espejo local.
     */
    public long crearAnticipo(Map<String, Object> campos) {
        URI url = baseAnticipos().build(true).toUri();
        JsonNode respuesta = http.post(url, Map.of("fields", campos), TokenAudience.GRAPH);
        if (respuesta == null || !respuesta.hasNonNull("id")) {
            throw new GraphException("SharePoint no devolvio el id del elemento creado");
        }
        long id = Long.parseLong(respuesta.get("id").asText());
        log.info("Anticipo creado en SharePoint con id {}", id);
        return id;
    }

    public void actualizarAnticipo(long itemId, Map<String, Object> campos) {
        URI url = baseAnticipos().pathSegment(String.valueOf(itemId), "fields").build(true).toUri();
        http.patch(url, campos, TokenAudience.GRAPH);
    }

    public JsonNode obtenerAnticipo(long itemId) {
        URI url = baseAnticipos()
                .pathSegment(String.valueOf(itemId))
                .queryParam("$expand", "fields")
                .build(true)
                .toUri();
        return http.get(url, TokenAudience.GRAPH);
    }

    /**
     * Pagina los elementos de la lista. Graph devuelve {@code @odata.nextLink} ya construido;
     * seguirlo tal cual es mas fiable que reconstruir el skiptoken a mano.
     */
    public Pagina listarAnticipos(String filtro, int tamano, String nextLink) {
        URI url;
        if (nextLink != null && !nextLink.isBlank()) {
            url = URI.create(nextLink);
        } else {
            UriComponentsBuilder b = baseAnticipos()
                    .queryParam("$expand", "fields")
                    .queryParam("$top", Math.min(Math.max(tamano, 1), 999));
            if (filtro != null && !filtro.isBlank()) {
                b.queryParam("$filter", codificar(filtro));
            }
            url = b.build(true).toUri();
        }

        JsonNode respuesta = http.get(url, TokenAudience.GRAPH);
        List<JsonNode> elementos = respuesta == null || !respuesta.has("value")
                ? List.of()
                : iterar(respuesta.get("value"));
        String siguiente = respuesta != null && respuesta.hasNonNull("@odata.nextLink")
                ? respuesta.get("@odata.nextLink").asText()
                : null;
        return new Pagina(elementos, siguiente);
    }

    // ---------------------------------------------------------------------------------
    // Cualquier lista del sitio de anticipos: la de trabajo o Historico_Anticipos
    // ---------------------------------------------------------------------------------

    private UriComponentsBuilder baseElementos(String listId) {
        return UriComponentsBuilder.fromUriString(props.graph().graphBaseUrl())
                .pathSegment("sites", props.graph().sites().anticiposSiteId(), "lists", listId, "items");
    }

    public long crearElemento(String listId, Map<String, Object> campos) {
        JsonNode respuesta = http.post(baseElementos(listId).build(true).toUri(), Map.of("fields", campos),
                TokenAudience.GRAPH);
        if (respuesta == null || !respuesta.hasNonNull("id")) {
            throw new GraphException("SharePoint no devolvio el id del elemento creado");
        }
        return Long.parseLong(respuesta.get("id").asText());
    }

    public void actualizarElemento(String listId, long itemId, Map<String, Object> campos) {
        http.patch(baseElementos(listId).pathSegment(String.valueOf(itemId), "fields").build(true).toUri(),
                campos, TokenAudience.GRAPH);
    }

    public JsonNode obtenerElemento(String listId, long itemId) {
        return http.get(baseElementos(listId)
                .pathSegment(String.valueOf(itemId))
                .queryParam("$expand", "fields")
                .build(true)
                .toUri(), TokenAudience.GRAPH);
    }

    /** IDs de los elementos cuyo campo numerico vale lo indicado. La columna debe estar indexada. */
    public List<Long> buscarPorNumero(String listId, String columna, long valor) {
        URI url = baseElementos(listId)
                .queryParam("$expand", codificar("fields($select=" + columna + ")"))
                .queryParam("$filter", codificar("fields/" + columna + " eq " + valor))
                .build(true)
                .toUri();
        JsonNode respuesta = http.get(url, TokenAudience.GRAPH);
        List<Long> ids = new java.util.ArrayList<>();
        if (respuesta != null && respuesta.has("value")) {
            respuesta.get("value").forEach(i -> ids.add(Long.parseLong(i.path("id").asText())));
        }
        return ids;
    }

    public List<ColumnaInfo> columnasDe(String listId) {
        return describirColumnas(props.graph().sites().anticiposSiteId(), listId);
    }

    /** Pagina los elementos de una lista trayendo solo las columnas indicadas. */
    public Pagina listarElementosConCampos(String listId, List<String> campos, String nextLink) {
        URI url = nextLink != null && !nextLink.isBlank()
                ? URI.create(nextLink)
                : baseElementos(listId)
                        .queryParam("$expand", codificar("fields($select=" + String.join(",", campos) + ")"))
                        .queryParam("$top", 999)
                        .build(true)
                        .toUri();
        return pagina(http.get(url, TokenAudience.GRAPH));
    }

    /**
     * Columna de eleccion.
     *
     * @param textoLibre si admite valores que no estan entre las opciones ("Permitir rellenar")
     */
    public record Eleccion(String columnaId, java.util.Set<String> opciones, boolean textoLibre, String mostrarComo) {

        public boolean admite(String valor) {
            return textoLibre || opciones.contains(valor);
        }
    }

    /** Columnas de eleccion de la lista: nombre interno → definicion. */
    public Map<String, Eleccion> eleccionesDe(String listId) {
        URI url = UriComponentsBuilder.fromUriString(props.graph().graphBaseUrl())
                .pathSegment("sites", props.graph().sites().anticiposSiteId(), "lists", listId, "columns")
                .build(true)
                .toUri();
        JsonNode respuesta = http.get(url, TokenAudience.GRAPH);
        Map<String, Eleccion> elecciones = new java.util.LinkedHashMap<>();
        if (respuesta != null && respuesta.has("value")) {
            for (JsonNode c : respuesta.get("value")) {
                JsonNode eleccion = c.path("choice");
                if (eleccion.isObject()) {
                    java.util.Set<String> valores = new java.util.LinkedHashSet<>();
                    eleccion.path("choices").forEach(v -> valores.add(v.asText()));
                    elecciones.put(c.path("name").asText(), new Eleccion(c.path("id").asText(), valores,
                            eleccion.path("allowTextEntry").asBoolean(false), eleccion.path("displayAs").asText(null)));
                }
            }
        }
        return elecciones;
    }

    /** Cambia la definicion de una columna (PATCH de columnDefinition). */
    public void actualizarColumna(String listId, String columnaId, Map<String, Object> cambios) {
        URI url = UriComponentsBuilder.fromUriString(props.graph().graphBaseUrl())
                .pathSegment("sites", props.graph().sites().anticiposSiteId(), "lists", listId, "columns", columnaId)
                .build(true)
                .toUri();
        http.patch(url, cambios, TokenAudience.GRAPH);
    }

    /** Crea una columna con una definicion de Graph (columnDefinition). */
    public JsonNode crearColumna(String listId, Map<String, Object> definicion) {
        URI url = UriComponentsBuilder.fromUriString(props.graph().graphBaseUrl())
                .pathSegment("sites", props.graph().sites().anticiposSiteId(), "lists", listId, "columns")
                .build(true)
                .toUri();
        return http.post(url, definicion, TokenAudience.GRAPH);
    }

    /** Como {@link #listarAnticipos} pero trayendo solo las columnas indicadas. */
    public Pagina listarAnticiposConCampos(List<String> campos, String nextLink) {
        URI url = nextLink != null && !nextLink.isBlank()
                ? URI.create(nextLink)
                : baseAnticipos()
                        .queryParam("$expand", codificar("fields($select=" + String.join(",", campos) + ")"))
                        .queryParam("$top", 999)
                        .build(true)
                        .toUri();
        return pagina(http.get(url, TokenAudience.GRAPH));
    }

    // ---------------------------------------------------------------------------------
    // Lista de cuentas bancarias (catalogos y correlativo FFWW)
    // ---------------------------------------------------------------------------------

    /** Crea un elemento en la lista de cuentas y devuelve su ID. */
    public long crearCuenta(Map<String, Object> campos) {
        URI url = baseCuentas().build(true).toUri();
        JsonNode respuesta = http.post(url, Map.of("fields", campos), TokenAudience.GRAPH);
        if (respuesta == null || !respuesta.hasNonNull("id")) {
            throw new GraphException("SharePoint no devolvio el id del elemento creado en la lista de cuentas");
        }
        return Long.parseLong(respuesta.get("id").asText());
    }

    /** Pagina la lista de cuentas trayendo solo las columnas indicadas. */
    public Pagina listarCuentasConCampos(List<String> campos, String nextLink) {
        URI url = nextLink != null && !nextLink.isBlank()
                ? URI.create(nextLink)
                : baseCuentas()
                        .queryParam("$expand", codificar("fields($select=" + String.join(",", campos) + ")"))
                        .queryParam("$top", 999)
                        .build(true)
                        .toUri();
        return pagina(http.get(url, TokenAudience.GRAPH));
    }

    private static Pagina pagina(JsonNode respuesta) {
        List<JsonNode> elementos = respuesta == null || !respuesta.has("value")
                ? List.of()
                : iterar(respuesta.get("value"));
        String siguiente = respuesta != null && respuesta.hasNonNull("@odata.nextLink")
                ? respuesta.get("@odata.nextLink").asText()
                : null;
        return new Pagina(elementos, siguiente);
    }

    public JsonNode obtenerCuenta(long itemId) {
        URI url = baseCuentas()
                .pathSegment(String.valueOf(itemId))
                .queryParam("$expand", "fields")
                .build(true)
                .toUri();
        return http.get(url, TokenAudience.GRAPH);
    }

    public void actualizarCuenta(long itemId, Map<String, Object> campos) {
        URI url = baseCuentas().pathSegment(String.valueOf(itemId), "fields").build(true).toUri();
        http.patch(url, campos, TokenAudience.GRAPH);
    }

    public Pagina listarCuentas(int tamano, String nextLink) {
        URI url;
        if (nextLink != null && !nextLink.isBlank()) {
            url = URI.create(nextLink);
        } else {
            url = baseCuentas()
                    .queryParam("$expand", "fields")
                    .queryParam("$top", Math.min(Math.max(tamano, 1), 999))
                    .build(true)
                    .toUri();
        }
        JsonNode respuesta = http.get(url, TokenAudience.GRAPH);
        List<JsonNode> elementos = respuesta == null || !respuesta.has("value")
                ? List.of()
                : iterar(respuesta.get("value"));
        String siguiente = respuesta != null && respuesta.hasNonNull("@odata.nextLink")
                ? respuesta.get("@odata.nextLink").asText()
                : null;
        return new Pagina(elementos, siguiente);
    }

    // ---------------------------------------------------------------------------------

    public record Pagina(List<JsonNode> elementos, String siguienteEnlace) {
        public boolean hayMas() {
            return siguienteEnlace != null && !siguienteEnlace.isBlank();
        }
    }

    /**
     * Consulta incremental. Graph devuelve solo lo que cambio desde el enlace anterior, lo
     * que evita releer 3 767 elementos en cada pasada para detectar las pocas aprobaciones
     * que hizo la otra Power App.
     *
     * @param deltaLink enlace devuelto por la llamada previa; nulo en la primera
     */
    public Delta deltaAnticipos(String deltaLink) {
        URI url = (deltaLink != null && !deltaLink.isBlank())
                ? URI.create(deltaLink)
                : baseAnticipos().path("/delta").build(true).toUri();
        return recorrerDelta(url);
    }

    /**
     * Consulta incremental de LISTA DE CUENTAS BANCARIAS, con la misma mecanica que la de
     * anticipos: la primera llamada trae todo y un enlace; las siguientes, solo lo que cambio.
     */
    public Delta deltaCuentas(String deltaLink) {
        URI url = (deltaLink != null && !deltaLink.isBlank())
                ? URI.create(deltaLink)
                : baseCuentas().path("/delta").build(true).toUri();
        return recorrerDelta(url);
    }

    private Delta recorrerDelta(URI url) {
        List<JsonNode> acumulados = new java.util.ArrayList<>();
        String siguienteDelta = null;
        URI actual = url;

        // Se agotan las paginas intermedias hasta obtener el deltaLink final.
        while (actual != null) {
            JsonNode respuesta = http.get(actual, TokenAudience.GRAPH);
            if (respuesta == null) {
                break;
            }
            if (respuesta.has("value")) {
                respuesta.get("value").forEach(acumulados::add);
            }
            if (respuesta.hasNonNull("@odata.nextLink")) {
                actual = URI.create(respuesta.get("@odata.nextLink").asText());
            } else {
                siguienteDelta = respuesta.hasNonNull("@odata.deltaLink")
                        ? respuesta.get("@odata.deltaLink").asText()
                        : null;
                actual = null;
            }
        }
        return new Delta(acumulados, siguienteDelta);
    }

    public record Delta(List<JsonNode> elementos, String deltaLink) {
    }

    /**
     * Resuelve el identificador compuesto de un sitio a partir de su URL.
     *
     * <p>Graph exige {@code host,siteCollectionId,siteId} y la configuracion solo trae la URL
     * legible para el sitio de cuentas. Se cachea porque no cambia.
     */
    public String resolverSiteId(String webUrl) {
        return cacheSiteIds.computeIfAbsent(webUrl, u -> {
            java.net.URI uri = java.net.URI.create(u);
            String ruta = uri.getPath();
            URI consulta = UriComponentsBuilder.fromUriString(props.graph().graphBaseUrl())
                    .path("/sites/" + uri.getHost() + ":" + ruta)
                    .build(true)
                    .toUri();
            JsonNode respuesta = http.get(consulta, TokenAudience.GRAPH);
            if (respuesta == null || !respuesta.hasNonNull("id")) {
                throw new GraphException("No se pudo resolver el site id de " + u);
            }
            String id = respuesta.get("id").asText();
            log.info("Site id de {} resuelto como {}", u, id);
            return id;
        });
    }

    private final java.util.Map<String, String> cacheSiteIds = new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * Localiza una lista por su nombre visible dentro de un sitio.
     *
     * <p>Util cuando se conoce el titulo ("LISTA DE CUENTAS BANCARIAS") pero no el GUID, o
     * para comprobar que el GUID configurado sigue apuntando a la lista correcta.
     */
    public java.util.Optional<ListaInfo> buscarListaPorNombre(String siteId, String nombre) {
        URI url = UriComponentsBuilder.fromUriString(props.graph().graphBaseUrl())
                .pathSegment("sites", siteId, "lists")
                .queryParam("$select", "id,name,displayName,webUrl")
                .build(true)
                .toUri();

        JsonNode respuesta = http.get(url, TokenAudience.GRAPH);
        if (respuesta == null || !respuesta.has("value")) {
            return java.util.Optional.empty();
        }
        for (JsonNode lista : respuesta.get("value")) {
            String display = lista.path("displayName").asText("");
            if (display.equalsIgnoreCase(nombre.trim())) {
                return java.util.Optional.of(new ListaInfo(
                        lista.path("id").asText(),
                        display,
                        lista.path("webUrl").asText(null)));
            }
        }
        return java.util.Optional.empty();
    }

    public record ListaInfo(String id, String nombre, String webUrl) {
    }

    /**
     * Devuelve la correspondencia entre nombre interno y nombre visible de cada columna.
     *
     * <p>Es la referencia imprescindible para escribir contra la lista: el export a CSV usa
     * las etiquetas traducidas ("BL", "Razon Social Beneficiario") mientras que la API exige
     * los nombres internos ({@code Referencia}, {@code RazonSocial}), y algunos vienen
     * codificados, como {@code Tipodeoperaci_x00f3_n} o {@code C_x00f3_digoAnticipo}.
     */
    public List<ColumnaInfo> describirColumnas(String siteId, String listId) {
        URI url = UriComponentsBuilder.fromUriString(props.graph().graphBaseUrl())
                .pathSegment("sites", siteId, "lists", listId, "columns")
                .build(true)
                .toUri();

        JsonNode respuesta = http.get(url, TokenAudience.GRAPH);
        List<ColumnaInfo> columnas = new java.util.ArrayList<>();
        if (respuesta == null || !respuesta.has("value")) {
            return columnas;
        }
        for (JsonNode c : respuesta.get("value")) {
            columnas.add(new ColumnaInfo(
                    c.path("name").asText(null),
                    c.path("displayName").asText(null),
                    tipoDe(c),
                    c.path("readOnly").asBoolean(false),
                    c.path("required").asBoolean(false)));
        }
        return columnas;
    }

    public record ColumnaInfo(String nombreInterno, String nombreVisible, String tipo,
                              boolean soloLectura, boolean obligatoria) {
    }

    /** El tipo llega como el nombre de la propiedad presente (text, number, choice, ...). */
    private static String tipoDe(JsonNode columna) {
        for (String candidato : List.of("text", "number", "boolean", "dateTime", "choice",
                "lookup", "personOrGroup", "currency", "calculated", "hyperlinkOrPicture")) {
            if (columna.has(candidato) && !columna.get(candidato).isNull()) {
                return candidato;
            }
        }
        return "desconocido";
    }

    /**
     * Lee una sola columna de la lista, paginando.
     *
     * <p>Pensado para LISTA DE CUENTAS BANCARIAS, que no es una tabla por filas sino varios
     * catalogos independientes apilados en columnas. Traer solo la columna que interesa
     * reduce la respuesta de forma notable frente a expandir todos los campos.
     */
    public List<String> valoresDeColumna(String siteId, String listId, String nombreInterno, int maximo) {
        List<String> valores = new java.util.ArrayList<>();
        String siguiente = null;

        do {
            URI url;
            if (siguiente != null) {
                url = URI.create(siguiente);
            } else {
                url = UriComponentsBuilder.fromUriString(props.graph().graphBaseUrl())
                        .pathSegment("sites", siteId, "lists", listId, "items")
                        .queryParam("$expand", codificar("fields($select=" + nombreInterno + ")"))
                        .queryParam("$top", 999)
                        .build(true)
                        .toUri();
            }

            JsonNode respuesta = http.get(url, TokenAudience.GRAPH);
            if (respuesta == null || !respuesta.has("value")) {
                break;
            }
            for (JsonNode item : respuesta.get("value")) {
                String v = item.path("fields").path(nombreInterno).asText("").trim();
                if (!v.isEmpty()) {
                    valores.add(v);
                }
            }
            siguiente = respuesta.hasNonNull("@odata.nextLink")
                    ? respuesta.get("@odata.nextLink").asText() : null;
        } while (siguiente != null && valores.size() < maximo);

        return valores;
    }

    private UriComponentsBuilder baseAnticipos() {
        return UriComponentsBuilder.fromUriString(props.graph().graphBaseUrl())
                .pathSegment("sites", props.graph().sites().anticiposSiteId(),
                        "lists", props.graph().lists().anticipos(), "items");
    }

    private UriComponentsBuilder baseCuentas() {
        // El site id de cuentas puede no estar configurado: se deriva de su URL.
        String siteId = props.graph().sites().cuentasSiteId();
        if (siteId == null || siteId.isBlank()) {
            siteId = resolverSiteId(props.graph().sites().cuentasWebUrl());
        }
        return UriComponentsBuilder.fromUriString(props.graph().graphBaseUrl())
                .pathSegment("sites", siteId, "lists", props.graph().lists().cuentas(), "items");
    }

    private static List<JsonNode> iterar(JsonNode array) {
        return java.util.stream.StreamSupport
                .stream(array.spliterator(), false)
                .toList();
    }

    /**
     * Codifica un valor de consulta OData ($filter, $expand) para las URL que se construyen con
     * {@code build(true)}, que exige los componentes ya codificados. Sin esto, el {@code =} de
     * {@code fields($select=...)} hace fallar la construccion con "Invalid character '='".
     */
    private static String codificar(String filtro) {
        return org.springframework.web.util.UriUtils.encodeQueryParam(filtro, java.nio.charset.StandardCharsets.UTF_8);
    }
}
