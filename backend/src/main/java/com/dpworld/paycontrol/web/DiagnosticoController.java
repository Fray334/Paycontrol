package com.dpworld.paycontrol.web;

import com.dpworld.paycontrol.config.PaycontrolProperties;
import com.dpworld.paycontrol.graph.GraphException;
import com.dpworld.paycontrol.graph.SharePointListClient;
import com.dpworld.paycontrol.graph.SharePointRestClient;
import com.dpworld.paycontrol.graph.MicrosoftTokenProvider;
import com.dpworld.paycontrol.graph.TokenAudience;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Comprobacion de la integracion con Microsoft.
 *
 * <p>Existe para responder de una sola llamada a "cual de las tres credenciales funciona,
 * que sitios y listas resuelve y como se llaman de verdad las columnas". Sin esto, cada
 * fallo obliga a probar peticiones sueltas a mano.
 *
 * <p>No devuelve ningun token ni fragmento de token: solo si la audiencia responde.
 */
@RestController
@RequestMapping("/api/v1/admin/diagnostico")
public class DiagnosticoController {

    private static final Logger log = LoggerFactory.getLogger(DiagnosticoController.class);

    private final MicrosoftTokenProvider tokenProvider;
    private final SharePointListClient listClient;
    private final SharePointRestClient restClient;
    private final PaycontrolProperties props;

    public DiagnosticoController(MicrosoftTokenProvider tokenProvider,
                                 SharePointListClient listClient,
                                 SharePointRestClient restClient,
                                 PaycontrolProperties props) {
        this.tokenProvider = tokenProvider;
        this.listClient = listClient;
        this.restClient = restClient;
        this.props = props;
    }

    @GetMapping("/graph")
    public Map<String, Object> diagnostico() {
        Map<String, Object> informe = new LinkedHashMap<>();
        informe.put("modoCredencial", tokenProvider.mode());

        // 1. Cada audiencia por separado: fallan de forma independiente.
        Map<String, Object> credenciales = new LinkedHashMap<>();
        for (TokenAudience audiencia : TokenAudience.values()) {
            try {
                String token = tokenProvider.token(audiencia);
                credenciales.put(audiencia.name(), Map.of(
                        "estado", "OK",
                        "longitudToken", token.length()));
            } catch (Exception e) {
                credenciales.put(audiencia.name(), Map.of(
                        "estado", "FALLO",
                        "motivo", String.valueOf(e.getMessage())));
            }
        }
        informe.put("credenciales", credenciales);

        // 2. Resolucion de sitios. El de cuentas suele no estar configurado y se deriva.
        Map<String, Object> sitios = new LinkedHashMap<>();
        sitios.put("anticipos", describirSitio(
                props.graph().sites().anticiposSiteId(), props.graph().sites().anticiposWebUrl()));
        sitios.put("cuentas", describirSitio(
                props.graph().sites().cuentasSiteId(), props.graph().sites().cuentasWebUrl()));
        informe.put("sitios", sitios);

        return informe;
    }

    private Map<String, Object> describirSitio(String siteIdConfigurado, String webUrl) {
        Map<String, Object> resultado = new LinkedHashMap<>();
        resultado.put("webUrl", webUrl);
        resultado.put("siteIdConfigurado", siteIdConfigurado == null || siteIdConfigurado.isBlank()
                ? "(vacio, se deriva de la URL)" : siteIdConfigurado);
        try {
            String siteId = (siteIdConfigurado != null && !siteIdConfigurado.isBlank())
                    ? siteIdConfigurado
                    : listClient.resolverSiteId(webUrl);
            resultado.put("siteIdResuelto", siteId);
            resultado.put("estado", "OK");
        } catch (GraphException e) {
            resultado.put("estado", "FALLO");
            resultado.put("motivo", String.valueOf(e.getMessage()));
        }
        return resultado;
    }

    /**
     * Esquema real de una lista: nombre interno frente a nombre visible de cada columna.
     * Es la referencia para saber contra que campos escribir.
     */
    @GetMapping("/columnas")
    public Map<String, Object> columnas() {
        Map<String, Object> informe = new LinkedHashMap<>();
        informe.put("anticipos", columnasDe(
                props.graph().sites().anticiposSiteId(),
                props.graph().sites().anticiposWebUrl(),
                props.graph().lists().anticipos()));
        informe.put("cuentas", columnasDe(
                props.graph().sites().cuentasSiteId(),
                props.graph().sites().cuentasWebUrl(),
                props.graph().lists().cuentas()));
        return informe;
    }

    private Map<String, Object> columnasDe(String siteIdConfigurado, String webUrl, String listId) {
        Map<String, Object> resultado = new LinkedHashMap<>();
        try {
            String siteId = (siteIdConfigurado != null && !siteIdConfigurado.isBlank())
                    ? siteIdConfigurado
                    : listClient.resolverSiteId(webUrl);
            List<SharePointListClient.ColumnaInfo> columnas =
                    listClient.describirColumnas(siteId, listId);
            resultado.put("estado", "OK");
            resultado.put("total", columnas.size());
            // Se omiten las columnas de sistema, que solo generan ruido.
            resultado.put("columnas", columnas.stream()
                    .filter(c -> c.nombreInterno() != null && !esDeSistema(c.nombreInterno()))
                    .toList());
        } catch (Exception e) {
            resultado.put("estado", "FALLO");
            resultado.put("motivo", String.valueOf(e.getMessage()));
        }
        return resultado;
    }

    private static boolean esDeSistema(String nombreInterno) {
        return nombreInterno.startsWith("_") || nombreInterno.startsWith("Odata")
                || List.of("ContentType", "Attachments", "Edit", "DocIcon", "ItemChildCount",
                        "FolderChildCount", "AppAuthor", "AppEditor", "ComplianceAssetId",
                        "LinkTitleNoMenu", "LinkTitle").contains(nombreInterno);
    }

    /**
     * Devuelve tal cual los campos de los primeros elementos de una lista.
     *
     * <p>Sirve para ver que nombres de campo llegan realmente en la respuesta, que no
     * siempre coinciden con los que declara {@code /columns}: las columnas de persona, por
     * ejemplo, aparecen como {@code <Nombre>LookupId} y solo si el elemento tiene valor.
     */
    @GetMapping("/muestra")
    public Map<String, Object> muestra(
            @org.springframework.web.bind.annotation.RequestParam(defaultValue = "cuentas") String lista,
            @org.springframework.web.bind.annotation.RequestParam(defaultValue = "3") int cantidad) {

        Map<String, Object> informe = new LinkedHashMap<>();
        try {
            List<com.fasterxml.jackson.databind.JsonNode> elementos = "anticipos".equalsIgnoreCase(lista)
                    ? listClient.listarAnticipos(null, Math.min(cantidad, 10), null).elementos()
                    : listClient.listarCuentas(Math.min(cantidad, 10), null).elementos();

            informe.put("estado", "OK");
            informe.put("devueltos", elementos.size());
            informe.put("elementos", elementos.stream()
                    .map(e -> e.path("fields"))
                    .toList());

            // Union de todos los nombres de campo presentes, para detectar los que faltan.
            java.util.TreeSet<String> nombres = new java.util.TreeSet<>();
            elementos.forEach(e -> e.path("fields").fieldNames().forEachRemaining(nombres::add));
            informe.put("camposPresentes", nombres);
        } catch (Exception e) {
            informe.put("estado", "FALLO");
            informe.put("motivo", String.valueOf(e.getMessage()));
        }
        return informe;
    }

    /** Usuarios del sitio con su identificador interno: la clave para los campos de persona. */
    @GetMapping("/usuarios")
    public Map<String, Object> usuarios() {
        Map<String, Object> informe = new LinkedHashMap<>();
        for (Map.Entry<String, String> sitio : Map.of(
                "anticipos", props.graph().sites().anticiposWebUrl(),
                "cuentas", props.graph().sites().cuentasWebUrl()).entrySet()) {
            try {
                List<SharePointRestClient.UsuarioSitio> usuarios =
                        restClient.listarUsuariosDelSitio(sitio.getValue());
                informe.put(sitio.getKey(), Map.of("estado", "OK", "total", usuarios.size(),
                        "usuarios", usuarios));
            } catch (Exception e) {
                informe.put(sitio.getKey(), Map.of("estado", "FALLO",
                        "motivo", String.valueOf(e.getMessage())));
            }
        }
        return informe;
    }
}
