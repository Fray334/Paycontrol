package com.dpworld.paycontrol.service;

import com.dpworld.paycontrol.config.PaycontrolProperties;
import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * Extraccion de datos de factura mediante Gemini.
 *
 * <p>Reemplaza a la accion HTTP del flujo 'Ejecutivo_enviar_facturas', con dos diferencias
 * relevantes: la clave de API se lee de configuracion en lugar de ir escrita en la URL del
 * flujo, y la respuesta se valida antes de usarse. Un modelo puede devolver un numero con
 * separadores de miles, una cadena vacia o un JSON envuelto en un bloque de codigo; nada de
 * eso debe llegar en crudo a la conciliacion.
 *
 * <p>Un documento puede contener varias facturas: el prompt pide una entrada por cada una y
 * exige preservar la correspondencia entre numero, total y referencia de embarque.
 */
@Component
public class GeminiFacturaClient {

    private static final Logger log = LoggerFactory.getLogger(GeminiFacturaClient.class);

    private static final String PROMPT = """
            You are an invoice extraction engine for logistics and port invoices.

            Analyze the attached document and extract all invoices found in the file.
            The file may contain one invoice or multiple invoices merged into a single PDF.
            Return one JSON object per invoice.

            Return only a strict JSON object with this exact structure:
            {
              "invoices": [
                { "invoice_number": "string", "total": 0, "shipping_reference": "string" }
              ]
            }

            Rules:
            - "invoice_number": the official invoice identifier, from labels such as Invoice Number,
              Factura, Factura Electronica, N de factura, or similar.
            - "total": the final payable invoice total only. Do not use subtotal, taxable amount or
              line amounts. Prefer Total, Monto Total, Invoice Total, Amount Due.
            - "shipping_reference": the shipment/customs document, searching for BL, B/L, MBL,
              Master BL, HBL, House BL, BK, Booking, Booking number, Bill of Lading, Bill No,
              Conocimiento de embarque, Referencia, Ref. embarque or Documento.
            - Search shipping_reference carefully in all parts of the invoice, especially
              observations, notes, descriptions, line item text and footer sections.
            - Return the document code exactly as printed, with no label and no extra words.
            - Never use a container number, a RUC/tax id, a booking date or the invoice number
              itself as shipping_reference. If an invoice cites several documents, return the one
              the charges belong to.
            - Preserve the correct relationship between invoice_number, total and shipping_reference
              for each invoice. Never mix values from different invoices.
            - Ignore non-invoice pages or sections.

            If no invoices are found, return:
            { "invoices": [ { "invoice_number": "", "total": 0, "shipping_reference": "" } ] }

            Output rules:
            - valid JSON object only
            - do not return markdown
            - do not return explanations
            - do not return extra keys
            - "total" must be a JSON number
            """;

    private final PaycontrolProperties props;
    private final RestClient http;
    private final com.fasterxml.jackson.databind.ObjectMapper objectMapper;

    public GeminiFacturaClient(PaycontrolProperties props,
                               RestClient.Builder builder,
                               com.fasterxml.jackson.databind.ObjectMapper objectMapper) {
        this.props = props;
        this.http = builder.build();
        this.objectMapper = objectMapper;
    }

    public record FacturaLeida(String numeroFactura, BigDecimal total, String shippingReference) {
    }

    public record Resultado(List<FacturaLeida> facturas, String respuestaCruda, String error) {
        public boolean exito() {
            return error == null;
        }
    }

    /** Lee un documento. Nunca lanza: un fallo de extraccion no debe abortar la rendicion. */
    public Resultado extraer(String nombreArchivo, byte[] contenido, String contentType) {
        PaycontrolProperties.Gemini cfg = props.gemini();

        if (cfg == null || !cfg.enabled()) {
            return new Resultado(List.of(), null, "La lectura automatica esta deshabilitada");
        }
        if (cfg.apiKey() == null || cfg.apiKey().isBlank()) {
            return new Resultado(List.of(), null, "Falta configurar la clave de Gemini");
        }

        // La clave viaja como parametro de consulta, que es lo que exige la API de Google.
        // Nunca se registra en log ni se devuelve al cliente.
        String url = UriComponentsBuilder.fromUriString(cfg.baseUrl())
                .pathSegment("models", cfg.model() + ":generateContent")
                .toUriString();

        Map<String, Object> cuerpo = Map.of(
                "contents", List.of(Map.of("parts", List.of(
                        Map.of("text", PROMPT),
                        Map.of("inline_data", Map.of(
                                "mime_type", contentType == null ? "application/pdf" : contentType,
                                "data", Base64.getEncoder().encodeToString(contenido)))))),
                "generationConfig", Map.of("response_mime_type", "application/json"));

        try {
            JsonNode respuesta = http.post()
                    .uri(java.net.URI.create(url))
                    .header("x-goog-api-key", cfg.apiKey())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(cuerpo)
                    .retrieve()
                    .body(JsonNode.class);

            String texto = respuesta == null ? null : respuesta
                    .path("candidates").path(0)
                    .path("content").path("parts").path(0)
                    .path("text").asText(null);

            if (texto == null || texto.isBlank()) {
                return new Resultado(List.of(), null, "El modelo no devolvio contenido");
            }

            return new Resultado(parsear(texto), texto, null);

        } catch (Exception e) {
            log.warn("Fallo la lectura automatica de '{}': {}", nombreArchivo, e.getMessage());
            return new Resultado(List.of(), null, "No se pudo leer el documento automaticamente");
        }
    }

    private List<FacturaLeida> parsear(String texto) {
        List<FacturaLeida> facturas = new ArrayList<>();
        try {
            JsonNode raiz = objectMapper.readTree(limpiar(texto));
            JsonNode array = raiz.path("invoices");
            if (!array.isArray()) {
                return facturas;
            }
            for (JsonNode nodo : array) {
                String numero = textoONull(nodo.path("invoice_number").asText(null));
                String referencia = textoONull(nodo.path("shipping_reference").asText(null));
                BigDecimal total = numero(nodo.path("total"));
                // Una entrada totalmente vacia es la senal de "no encontre facturas".
                if (numero == null && referencia == null && total == null) {
                    continue;
                }
                facturas.add(new FacturaLeida(numero, total, referencia));
            }
        } catch (Exception e) {
            log.warn("La respuesta del modelo no es JSON valido: {}", e.getMessage());
        }
        return facturas;
    }

    /** Retira el bloque de codigo con el que algunos modelos envuelven el JSON. */
    private static String limpiar(String texto) {
        String t = texto.trim();
        if (t.startsWith("```")) {
            int primerSalto = t.indexOf('\n');
            if (primerSalto > 0) {
                t = t.substring(primerSalto + 1);
            }
            int cierre = t.lastIndexOf("```");
            if (cierre > 0) {
                t = t.substring(0, cierre);
            }
        }
        return t.trim();
    }

    /**
     * Convierte el total a numero. Aunque el prompt exige un JSON number, conviene tolerar
     * texto: un "1,234.56" interpretado como 1 falsearia la conciliacion sin avisar.
     */
    private static BigDecimal numero(JsonNode nodo) {
        if (nodo == null || nodo.isNull() || nodo.isMissingNode()) {
            return null;
        }
        if (nodo.isNumber()) {
            return nodo.decimalValue();
        }
        String texto = nodo.asText("").trim();
        if (texto.isEmpty()) {
            return null;
        }
        // Descarta simbolos de moneda y separadores de miles.
        String limpio = texto.replaceAll("[^0-9.,-]", "");
        if (limpio.contains(",") && limpio.contains(".")) {
            limpio = limpio.lastIndexOf(',') > limpio.lastIndexOf('.')
                    ? limpio.replace(".", "").replace(',', '.')   // formato europeo
                    : limpio.replace(",", "");                     // formato anglosajon
        } else if (limpio.contains(",")) {
            limpio = limpio.replace(',', '.');
        }
        try {
            return new BigDecimal(limpio);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String textoONull(String valor) {
        if (valor == null) {
            return null;
        }
        String limpio = valor.trim();
        return (limpio.isEmpty() || "null".equalsIgnoreCase(limpio) || "NA".equalsIgnoreCase(limpio))
                ? null : limpio;
    }
}
