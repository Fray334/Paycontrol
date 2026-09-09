package com.dpworld.paycontrol.graph;

import com.dpworld.paycontrol.config.PaycontrolProperties;
import com.fasterxml.jackson.databind.JsonNode;
import java.net.URI;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * Resuelve el campo Integral contra el libro Excel del cubo.
 *
 * <p>Reproduce en dos pasos lo que los flujos hacian con un Office Script:
 * <ol>
 *   <li>{@code workbook/functions/match} localiza la fila que contiene la referencia;</li>
 *   <li>{@code range(address='C&lt;fila&gt;')} lee el valor del Integral en esa fila.</li>
 * </ol>
 *
 * <p>La hoja consultada depende del tipo de operacion: Exportacion busca por BK, el resto
 * por BL. Si el primer libro no encuentra nada, se repite contra el libro alternativo,
 * igual que hacia la rama Condition_1 del flujo original.
 */
@Component
public class ExcelIntegralClient {

    private static final Logger log = LoggerFactory.getLogger(ExcelIntegralClient.class);

    private final GraphHttp http;
    private final PaycontrolProperties props;

    public ExcelIntegralClient(GraphHttp http, PaycontrolProperties props) {
        this.http = http;
        this.props = props;
    }

    /**
     * @param referencia BK cuando la operacion es de exportacion, BL en caso contrario
     * @param exportacion determina la hoja a consultar
     * @return el Integral encontrado, o vacio si no aparece en ninguno de los dos libros
     */
    public Optional<String> buscar(String referencia, boolean exportacion) {
        PaycontrolProperties.Integral cfg = props.integral();
        if (cfg == null || !cfg.enabled()) {
            return Optional.empty();
        }
        if (referencia == null || referencia.isBlank()) {
            return Optional.empty();
        }

        String hoja = exportacion ? cfg.exportSheet() : cfg.importSheet();

        Optional<String> principal = consultarLibro(cfg.driveId(), cfg.itemId(), hoja, referencia.trim(), cfg);
        if (principal.isPresent()) {
            return principal;
        }

        if (cfg.fallbackDriveId() != null && !cfg.fallbackDriveId().isBlank()) {
            log.debug("Integral no hallado en el libro principal; se consulta el alternativo");
            return consultarLibro(cfg.fallbackDriveId(), cfg.fallbackItemId(), hoja, referencia.trim(), cfg);
        }
        return Optional.empty();
    }

    private Optional<String> consultarLibro(String driveId, String itemId, String hoja, String referencia,
                                            PaycontrolProperties.Integral cfg) {
        if (driveId == null || driveId.isBlank() || itemId == null || itemId.isBlank()) {
            return Optional.empty();
        }
        try {
            Integer fila = buscarFila(driveId, itemId, hoja, referencia, cfg);
            if (fila == null) {
                return Optional.empty();
            }
            return leerCelda(driveId, itemId, hoja, cfg.resultColumn() + fila);
        } catch (GraphException e) {
            // Un libro inaccesible no debe impedir el registro del anticipo: el Integral se
            // completa despues, igual que ocurria cuando el Office Script fallaba.
            log.warn("No se pudo resolver el Integral para '{}': {}", referencia, e.getMessage());
            return Optional.empty();
        }
    }

    private Integer buscarFila(String driveId, String itemId, String hoja, String referencia,
                               PaycontrolProperties.Integral cfg) {
        URI url = UriComponentsBuilder.fromUriString(props.graph().graphBaseUrl())
                .pathSegment("drives", driveId, "items", itemId, "workbook", "functions", "match")
                .build()
                .toUri();

        Map<String, Object> cuerpo = Map.of(
                "lookupValue", referencia,
                "lookupArray", Map.of("address", hoja + "!" + cfg.lookupColumn() + ":" + cfg.lookupColumn()),
                "matchType", 0);

        JsonNode respuesta = http.post(url, cuerpo, TokenAudience.GRAPH);
        if (respuesta == null) {
            return null;
        }
        // MATCH devuelve el error #N/A en 'error' cuando no encuentra el valor.
        if (respuesta.hasNonNull("error") && !respuesta.get("error").isNull()) {
            return null;
        }
        JsonNode valor = respuesta.get("value");
        if (valor == null || valor.isNull() || !valor.canConvertToInt()) {
            return null;
        }
        return valor.asInt();
    }

    private Optional<String> leerCelda(String driveId, String itemId, String hoja, String direccion) {
        URI url = UriComponentsBuilder.fromUriString(props.graph().graphBaseUrl())
                .pathSegment("drives", driveId, "items", itemId, "workbook", "worksheets", hoja)
                .path("/range(address='" + direccion + "')")
                .build()
                .toUri();

        JsonNode respuesta = http.get(url, TokenAudience.GRAPH);
        if (respuesta == null) {
            return Optional.empty();
        }
        JsonNode valores = respuesta.path("values");
        if (!valores.isArray() || valores.isEmpty()) {
            return Optional.empty();
        }
        JsonNode primeraFila = valores.get(0);
        if (!primeraFila.isArray() || primeraFila.isEmpty()) {
            return Optional.empty();
        }
        String texto = primeraFila.get(0).asText("").trim();
        return texto.isEmpty() ? Optional.empty() : Optional.of(texto);
    }
}
