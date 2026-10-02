package com.dpworld.paycontrol.graph;

import com.dpworld.paycontrol.config.PaycontrolProperties;
import com.fasterxml.jackson.databind.JsonNode;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.util.UriUtils;

/**
 * Directorio para elegir destinatarios de correo (docs/specs/destinatarios-registro.md).
 *
 * <p>A diferencia de {@link GraphUsersClient#buscarPorNombre}, no se limita a la empresa configurada:
 * recorre todo el directorio (195 251 usuarios el 02/10/2026, 914 de DP World Logistics) y ademas
 * las listas de distribucion, porque todas las casillas dpwl.* en copia son listas, no usuarios.
 *
 * <p>Lo que devuelve no lleva ningun identificador de Microsoft: al navegador solo le hace falta el
 * nombre, el correo y lo justo para distinguir homonimos.
 */
@Component
public class DirectorioCorreoClient {

    private static final int POR_TIPO = 25;

    private final GraphHttp http;
    private final PaycontrolProperties props;

    public DirectorioCorreoClient(GraphHttp http, PaycontrolProperties props) {
        this.http = http;
        this.props = props;
    }

    /** Un destinatario posible: persona o lista. */
    public record Entrada(String tipo, String nombre, String correo, String empresa, String departamento,
                          String cargo) {
    }

    /**
     * Busca por el principio de cualquier palabra del nombre o del correo. Exige tres caracteres:
     * con 195 000 usuarios, menos devuelve ruido.
     */
    public List<Entrada> buscar(String texto) {
        String t = limpiar(texto);
        if (t.length() < 3) {
            return List.of();
        }
        String busqueda = "\"displayName:" + t + "\" OR \"mail:" + t + "\"";
        List<Entrada> resultado = new ArrayList<>();
        // Solo miembros: el directorio tiene tambien invitados externos (clientes, proveedores, cuentas
        // de Gmail) que tapaban a la gente de DP World en los resultados (02/10/2026).
        for (JsonNode u : consultar("users", busqueda, "accountEnabled eq true and userType eq 'Member'",
                "displayName,mail,companyName,department,jobTitle")) {
            String correo = texto(u, "mail");
            if (correo != null) {
                resultado.add(new Entrada("USUARIO", texto(u, "displayName"), correo.toLowerCase(Locale.ROOT),
                        texto(u, "companyName"), texto(u, "department"), texto(u, "jobTitle")));
            }
        }
        for (JsonNode g : consultar("groups", busqueda, "mailEnabled eq true", "displayName,mail,description")) {
            String correo = texto(g, "mail");
            if (correo != null) {
                resultado.add(new Entrada("LISTA", texto(g, "displayName"), correo.toLowerCase(Locale.ROOT),
                        null, null, texto(g, "description")));
            }
        }
        return resultado;
    }

    /** Busca una direccion exacta, primero entre usuarios y luego entre listas. */
    public Optional<Entrada> porCorreo(String correo) {
        String c = correo == null ? "" : correo.trim().toLowerCase(Locale.ROOT).replace("'", "''");
        if (c.isEmpty()) {
            return Optional.empty();
        }
        String filtro = "mail eq '" + c + "' or proxyAddresses/any(p:p eq 'smtp:" + c + "')";
        for (JsonNode u : consultar("users", null, filtro, "displayName,mail,companyName,department,jobTitle,accountEnabled")) {
            if (u.path("accountEnabled").asBoolean(true)) {
                return Optional.of(new Entrada("USUARIO", texto(u, "displayName"), correo.trim().toLowerCase(Locale.ROOT),
                        texto(u, "companyName"), texto(u, "department"), texto(u, "jobTitle")));
            }
        }
        for (JsonNode g : consultar("groups", null, filtro, "displayName,mail,description")) {
            return Optional.of(new Entrada("LISTA", texto(g, "displayName"), correo.trim().toLowerCase(Locale.ROOT),
                    null, null, texto(g, "description")));
        }
        return Optional.empty();
    }

    private List<JsonNode> consultar(String coleccion, String busqueda, String filtro, String campos) {
        StringBuilder url = new StringBuilder(props.graph().graphBaseUrl()).append('/').append(coleccion)
                .append("?$select=").append(campos).append("&$top=").append(POR_TIPO).append("&$count=true");
        if (busqueda != null) {
            url.append("&$search=").append(UriUtils.encodeQueryParam(busqueda, StandardCharsets.UTF_8));
        }
        if (filtro != null) {
            url.append("&$filter=").append(UriUtils.encodeQueryParam(filtro, StandardCharsets.UTF_8));
        }
        // $search, $count y los filtros avanzados exigen ConsistencyLevel: eventual.
        JsonNode r = http.ejecutar(TokenAudience.GRAPH, token -> http.client().get()
                .uri(URI.create(url.toString()))
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .header("ConsistencyLevel", "eventual")
                .accept(MediaType.APPLICATION_JSON)
                .retrieve()
                .body(JsonNode.class));
        List<JsonNode> lista = new ArrayList<>();
        if (r != null && r.has("value")) {
            r.get("value").forEach(lista::add);
        }
        return lista;
    }

    /** Solo letras, numeros y lo que aparece en un correo: el texto va dentro de una consulta. */
    static String limpiar(String texto) {
        if (texto == null) {
            return "";
        }
        String t = texto.trim().replaceAll("[^\\p{L}\\p{N} .@_-]", "");
        return t.length() > 60 ? t.substring(0, 60) : t;
    }

    private static String texto(JsonNode n, String campo) {
        JsonNode v = n.path(campo);
        if (v.isMissingNode() || v.isNull()) {
            return null;
        }
        String s = v.asText("").trim();
        return s.isEmpty() ? null : s;
    }
}
