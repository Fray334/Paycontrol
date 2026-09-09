package com.dpworld.paycontrol.graph;

import com.dpworld.paycontrol.config.PaycontrolProperties;
import com.fasterxml.jackson.databind.JsonNode;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.util.UriUtils;

/**
 * Busqueda de personas en el directorio de Entra ID.
 *
 * <p>Reemplaza al conector 'Search for users (V2)' de Power Automate: la misma consulta, pero
 * hecha desde el backend, de modo que el resultado siempre refleja el directorio en ese
 * instante y no una copia que alguien tenga que acordarse de actualizar.
 *
 * <p><strong>Esto NO devuelve el LookupId de SharePoint.</strong> El {@code id} de Graph es el
 * GUID del objeto en el directorio; las columnas de tipo persona de una lista necesitan el
 * entero que ese sitio concreto asigna en su 'User Information List'. Lo que se aprovecha de
 * aqui es el correo, que es la unica pieza que permite resolver despues ese entero. Ver
 * {@link com.dpworld.paycontrol.domain.SitioSharePoint}.
 */
@Component
public class GraphUsersClient {

    private static final Logger log = LoggerFactory.getLogger(GraphUsersClient.class);

    /** Campos que reproduce el conector de Power Automate, mas lo que necesitamos nosotros. */
    private static final String CAMPOS =
            "id,displayName,mail,userPrincipalName,jobTitle,department,companyName,accountEnabled";

    private final GraphHttp http;
    private final PaycontrolProperties props;

    public GraphUsersClient(GraphHttp http, PaycontrolProperties props) {
        this.http = http;
        this.props = props;
    }

    /**
     * @param direccion correo con el que se resolvera el LookupId; puede faltar
     * @param habilitado {@code false} en una cuenta cesada o deshabilitada
     */
    public record UsuarioDirectorio(String id, String nombre, String direccion, String correo,
                                    String upn, String puesto, String area, boolean habilitado) {
    }

    /**
     * Todas las direcciones conocidas de una persona, buscada por cualquiera de ellas.
     *
     * <p>Es la pieza que permite relacionar el correo con el que alguien inicia sesion
     * ({@code eramirezq@pe.dpworld.com}) con el que SharePoint guarda en sus columnas de persona
     * ({@code eduardo.ramirezq@dpworld.com}). Son alias del mismo objeto de Entra ID, y el
     * directorio es la unica fuente que lo afirma; deducirlo del patron del correo acierta casi
     * siempre, y "casi" no basta cuando el resultado concede acceso a anticipos de otro.
     *
     * @return direcciones en minusculas, o lista vacia si no hay coincidencia o falta permiso
     */
    public List<String> direccionesDe(String direccion) {
        String valor = normalizarDireccion(direccion);
        if (valor.isEmpty()) {
            return List.of();
        }

        String filtro = "mail eq '" + escapar(valor) + "'"
                + " or userPrincipalName eq '" + escapar(valor) + "'";

        String url = props.graph().graphBaseUrl() + "/users"
                + "?$filter=" + UriUtils.encodeQueryParam(filtro, StandardCharsets.UTF_8)
                + "&$select=" + CAMPOS + ",proxyAddresses"
                + "&$top=2";

        JsonNode respuesta = http.ejecutar(TokenAudience.GRAPH, token -> http.client().get()
                .uri(URI.create(url))
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .header("ConsistencyLevel", "eventual")
                .accept(MediaType.APPLICATION_JSON)
                .retrieve()
                .body(JsonNode.class));

        JsonNode valores = respuesta == null ? null : respuesta.get("value");
        if (valores == null || valores.isEmpty()) {
            return List.of();
        }
        // Dos objetos distintos con el mismo correo no deberia ocurrir. Si ocurre, ninguno es
        // fiable: es preferible no resolver que atribuir los anticipos a la persona equivocada.
        if (valores.size() > 1) {
            log.warn("El directorio devolvio {} personas para {}: no se resuelve", valores.size(), valor);
            return List.of();
        }

        JsonNode u = valores.get(0);
        List<String> direcciones = new ArrayList<>();
        agregar(direcciones, texto(u, "mail"));
        agregar(direcciones, texto(u, "userPrincipalName"));
        for (JsonNode p : u.path("proxyAddresses")) {
            String bruto = p.asText("");
            // Vienen como 'SMTP:principal@dominio' y 'smtp:alias@dominio'.
            int corte = bruto.indexOf(':');
            agregar(direcciones, corte < 0 ? bruto : bruto.substring(corte + 1));
        }
        return direcciones;
    }

    private static void agregar(List<String> destino, String direccion) {
        if (direccion == null || direccion.isBlank() || !direccion.contains("@")) {
            return;
        }
        String limpia = direccion.trim().toLowerCase(Locale.ROOT);
        if (!destino.contains(limpia)) {
            destino.add(limpia);
        }
    }

    /** Solo lo que puede formar parte de una direccion, para no inyectar en el filtro OData. */
    private static String normalizarDireccion(String valor) {
        if (valor == null) {
            return "";
        }
        String limpio = valor.trim().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9@._+-]", "");
        return limpio.length() > 120 || !limpio.contains("@") ? "" : limpio;
    }

    /**
     * Busca por nombre dentro de la empresa configurada.
     *
     * @param nombre prefijo del nombre para mostrar; se exige al menos dos caracteres para no
     *               traerse el directorio entero en cada pulsacion
     */
    public List<UsuarioDirectorio> buscarPorNombre(String nombre) {
        String termino = normalizar(nombre);
        if (termino.length() < 2) {
            return List.of();
        }

        String filtro = "companyName eq '" + escapar(props.graph().directorio().empresa()) + "'"
                + " and startswith(displayName,'" + escapar(termino) + "')";

        String url = props.graph().graphBaseUrl() + "/users"
                + "?$filter=" + UriUtils.encodeQueryParam(filtro, StandardCharsets.UTF_8)
                + "&$select=" + CAMPOS
                + "&$count=true"
                + "&$top=" + props.graph().directorio().maxResultados();

        // 'ConsistencyLevel: eventual' junto a $count no es opcional: companyName no es
        // filtrable en la consulta normal y sin esta cabecera Graph responde 400.
        JsonNode respuesta = http.ejecutar(TokenAudience.GRAPH, token -> http.client().get()
                .uri(URI.create(url))
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .header("ConsistencyLevel", "eventual")
                .accept(MediaType.APPLICATION_JSON)
                .retrieve()
                .body(JsonNode.class));

        List<UsuarioDirectorio> usuarios = new ArrayList<>();
        if (respuesta != null && respuesta.has("value")) {
            for (JsonNode u : respuesta.get("value")) {
                usuarios.add(convertir(u));
            }
        }
        log.info("Busqueda en el directorio por '{}': {} coincidencias", termino, usuarios.size());
        return usuarios;
    }

    private static UsuarioDirectorio convertir(JsonNode u) {
        String correo = texto(u, "mail");
        String upn = texto(u, "userPrincipalName");
        // Una cuenta sin buzon no tiene 'mail'. El UPN sirve igual para ensureuser, asi que
        // descartarla dejaria fuera a personas que si pueden aprobar.
        String direccion = correo != null ? correo : upn;
        return new UsuarioDirectorio(
                texto(u, "id"),
                texto(u, "displayName"),
                direccion == null ? null : direccion.toLowerCase(Locale.ROOT),
                correo,
                upn,
                texto(u, "jobTitle"),
                texto(u, "department"),
                u.path("accountEnabled").asBoolean(true));
    }

    private static String texto(JsonNode nodo, String campo) {
        JsonNode n = nodo.path(campo);
        if (n.isMissingNode() || n.isNull()) {
            return null;
        }
        String v = n.asText("").trim();
        return v.isEmpty() ? null : v;
    }

    /** Deja solo lo que puede formar parte de un nombre, y acota la longitud. */
    private static String normalizar(String valor) {
        if (valor == null) {
            return "";
        }
        String limpio = valor.trim().replaceAll("[^\\p{L}\\p{M}0-9 .'-]", "");
        return limpio.length() > 60 ? limpio.substring(0, 60) : limpio;
    }

    /**
     * Escapa el valor para un literal de cadena de OData.
     *
     * <p>Es un control de seguridad, no un detalle de formato: la comilla simple cierra el
     * literal, y sin duplicarla un nombre como O'Brien no solo falla, sino que permite
     * inyectar condiciones en el filtro que se envia a Graph.
     */
    private static String escapar(String valor) {
        return valor == null ? "" : valor.replace("'", "''");
    }
}
