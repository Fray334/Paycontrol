package com.dpworld.paycontrol.service;

import com.dpworld.paycontrol.config.PaycontrolProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

/**
 * Lectura de facturas con Gemini, escrita alrededor de sus limites: 15 llamadas por minuto,
 * 500 al dia, y un modelo que de vez en cuando contesta que esta ocupado.
 *
 * <p>Cuatro decisiones sostienen el gasto, medidas el 21/09/2026 sobre facturas de prueba:
 * <ol>
 *   <li><b>Por lotes.</b> Todos los PDF de un envio van en una sola llamada, no uno por llamada.
 *       Las instrucciones se pagan una vez en lugar de N veces: con dos documentos, 2 168 -> 1 426
 *       tokens (-34 %) y 2 llamadas -> 1; con diez, el ahorro ronda el 40 % y son diez llamadas
 *       menos contra el tope diario.</li>
 *   <li><b>Esquema de salida.</b> Se declara la forma del JSON en la peticion, asi que el prompt
 *       ya no gasta lineas explicando el formato ni pidiendo que no devuelva markdown, y la
 *       respuesta no hay que desenvolverla.</li>
 *   <li><b>Memoria por archivo.</b> Cada PDF se identifica por su huella SHA-256; si ya se leyo
 *       con este mismo modelo y prompt, se reutiliza lo extraido y no se gasta ni un token. Los
 *       reintentos tras un fallo de red y los envios descartados y vueltos a subir dejan de
 *       costar.</li>
 *   <li><b>Turno antes de llamar.</b> Las peticiones salen espaciadas ({@link LimitadorGemini}),
 *       que es la unica forma de no provocar uno mismo los 429 que luego hay que reintentar.</li>
 * </ol>
 *
 * <p>Se descarto apagar el «pensamiento» del modelo: {@code thinkingBudget} lo rechaza con un 400
 * y la medicion da 0 tokens de pensamiento de todos modos. Tambien se descarto la respuesta en
 * streaming: reparte los mismos tokens en mas trozos, no reduce el coste ni la cuota, y complica
 * el reintento; para detectar una llamada colgada basta el tiempo limite.
 */
@Component
public class GeminiFacturaClient {

    private static final Logger log = LoggerFactory.getLogger(GeminiFacturaClient.class);

    /**
     * Sube de uno cuando cambie el texto de abajo: forma parte de la clave de la memoria, de modo
     * que un prompt nuevo no sirva resultados leidos con el anterior.
     */
    static final int VERSION_PROMPT = 2;

    private static final String PROMPT = """
            Extract every invoice from each attached PDF.
            Each PDF may hold one invoice or several merged; return one entry per invoice, keeping
            invoice_number, total and document together, never mixing values across invoices.
            total: the final payable total of that invoice (not subtotal, not line amounts).
            document: the shipping/customs code (BL, B/L, MBL, HBL, House BL, BK, Booking, Bill of
            Lading, conocimiento de embarque), exactly as printed, searched everywhere including
            observations, notes, line text and footers; never a container number, a tax id, a date
            or the invoice number itself.
            file_index: the 1-based position of the PDF the invoice came from, as labelled.
            If a PDF holds no invoice, return no entry for it.
            """;

    /** Forma exacta de la respuesta; sustituye a las instrucciones de formato del prompt. */
    private static final Map<String, Object> ESQUEMA = Map.of(
            "type", "object",
            "properties", Map.of("invoices", Map.of(
                    "type", "array",
                    "items", Map.of(
                            "type", "object",
                            "properties", new LinkedHashMap<>(Map.of(
                                    "file_index", Map.of("type", "integer"),
                                    "invoice_number", Map.of("type", "string"),
                                    "total", Map.of("type", "number"),
                                    "document", Map.of("type", "string"))),
                            "required", List.of("file_index", "invoice_number", "total", "document")))),
            "required", List.of("invoices"));

    /** Codigos que merecen otro intento: el modelo ocupado, saturado o cortado por el camino. */
    private static final List<Integer> REINTENTABLES = List.of(408, 429, 500, 502, 503, 504);

    private final PaycontrolProperties props;
    private final RestClient http;
    private final ObjectMapper objectMapper;
    private final LimitadorGemini limitador;
    private final JdbcClient jdbc;

    public GeminiFacturaClient(PaycontrolProperties props,
                               RestClient.Builder builder,
                               ObjectMapper objectMapper,
                               LimitadorGemini limitador,
                               JdbcClient jdbc) {
        this.props = props;
        this.http = builder.build();
        this.objectMapper = objectMapper;
        this.limitador = limitador;
        this.jdbc = jdbc;
    }

    // ---------------------------------------------------------------------------------
    // Contratos
    // ---------------------------------------------------------------------------------

    public record FacturaLeida(String numeroFactura, BigDecimal total, String shippingReference) {
    }

    /** Lo leido de un documento. {@code deCache} indica que no costo tokens. */
    public record LecturaDocumento(String nombre, List<FacturaLeida> facturas, String error, boolean deCache) {

        public boolean exito() {
            return error == null;
        }
    }

    public record Lectura(List<LecturaDocumento> documentos, int llamadas, int documentosDesdeCache,
                          int tokensEntrada, int tokensSalida, int reintentos) {
    }

    /** Un documento a leer. */
    public record Documento(String nombre, byte[] contenido, String contentType) {
    }

    // ---------------------------------------------------------------------------------
    // Lectura
    // ---------------------------------------------------------------------------------

    /**
     * Lee todos los documentos de un envio. Nunca lanza por un fallo del modelo: quien rinde
     * siempre puede continuar a mano, y el detalle del fallo viaja en cada documento.
     */
    public Lectura leer(List<Documento> documentos) {
        PaycontrolProperties.Gemini cfg = props.gemini();
        if (cfg == null || !cfg.enabled()) {
            return fallida(documentos, "La lectura automática está deshabilitada");
        }
        if (cfg.apiKey() == null || cfg.apiKey().isBlank()) {
            return fallida(documentos, "Falta configurar la clave de Gemini");
        }

        Map<String, LecturaDocumento> resultados = new LinkedHashMap<>();
        List<Documento> porLeer = new ArrayList<>();
        int desdeCache = 0;

        // 1. Lo ya leido antes no se vuelve a mandar.
        for (Documento d : documentos) {
            List<FacturaLeida> memorizadas = enCache(huella(d.contenido()), cfg.model());
            if (memorizadas != null) {
                resultados.put(clave(d), new LecturaDocumento(d.nombre(), memorizadas, null, true));
                desdeCache++;
            } else {
                porLeer.add(d);
            }
        }
        if (desdeCache > 0) {
            limitador.registrarCache(desdeCache);
            log.info("Lectura de facturas: {} de {} documentos servidos de memoria", desdeCache, documentos.size());
        }

        // 2. El resto, agrupado en las menos llamadas posibles.
        int llamadas = 0;
        int reintentos = 0;
        int tokensEntrada = 0;
        int tokensSalida = 0;
        for (List<Documento> grupo : agrupar(porLeer, cfg)) {
            Respuesta r = llamarConReintentos(grupo, cfg);
            llamadas += r.llamadas();
            reintentos += r.reintentos();
            tokensEntrada += r.tokensEntrada();
            tokensSalida += r.tokensSalida();
            for (int i = 0; i < grupo.size(); i++) {
                Documento d = grupo.get(i);
                if (r.error() != null) {
                    resultados.put(clave(d), new LecturaDocumento(d.nombre(), List.of(), r.error(), false));
                    continue;
                }
                List<FacturaLeida> facturas = r.porDocumento().getOrDefault(i + 1, List.of());
                resultados.put(clave(d), new LecturaDocumento(d.nombre(), facturas, null, false));
                guardarEnCache(huella(d.contenido()), cfg.model(), d.contenido().length, facturas);
            }
        }

        List<LecturaDocumento> ordenados = new ArrayList<>();
        for (Documento d : documentos) {
            ordenados.add(resultados.getOrDefault(clave(d),
                    new LecturaDocumento(d.nombre(), List.of(), "No se pudo leer el documento", false)));
        }
        limitador.avisarSiQuedaPoca();
        return new Lectura(ordenados, llamadas, desdeCache, tokensEntrada, tokensSalida, reintentos);
    }

    /**
     * Reparte los documentos en llamadas, por numero y por tamano.
     *
     * <p>El limite de la peticion no es el numero de archivos sino los bytes que caben en ella; un
     * grupo demasiado grande no se rechaza con un error claro, tarda y falla.
     */
    private List<List<Documento>> agrupar(List<Documento> documentos, PaycontrolProperties.Gemini cfg) {
        List<List<Documento>> grupos = new ArrayList<>();
        List<Documento> actual = new ArrayList<>();
        long bytes = 0;
        for (Documento d : documentos) {
            // Base64 agranda el contenido un tercio; el limite se mide sobre lo que viaja.
            long peso = (long) (d.contenido().length * 1.37);
            boolean cabe = actual.size() < cfg.documentosPorLlamada()
                    && (actual.isEmpty() || bytes + peso <= cfg.bytesPorLlamada());
            if (!cabe) {
                grupos.add(actual);
                actual = new ArrayList<>();
                bytes = 0;
            }
            actual.add(d);
            bytes += peso;
        }
        if (!actual.isEmpty()) {
            grupos.add(actual);
        }
        return grupos;
    }

    private record Respuesta(Map<Integer, List<FacturaLeida>> porDocumento, String error,
                             int llamadas, int reintentos, int tokensEntrada, int tokensSalida) {
    }

    /**
     * Una llamada con su politica de reintentos.
     *
     * <p>Se reintenta lo que puede mejorar solo —modelo ocupado, saturado, corte de red— y no lo
     * que va a fallar igual —clave invalida, peticion mal formada—, que solo gastaria cuota. La
     * espera crece con cada intento y respeta el {@code retryDelay} que manda Google cuando lo
     * manda, que es mejor estimacion que cualquiera propia.
     */
    private Respuesta llamarConReintentos(List<Documento> grupo, PaycontrolProperties.Gemini cfg) {
        String url = cfg.baseUrl() + "/models/" + cfg.model() + ":generateContent";
        Map<String, Object> cuerpo = cuerpo(grupo);
        int maxIntentos = Math.max(cfg.reintentos(), 1);

        for (int intento = 1; intento <= maxIntentos; intento++) {
            limitador.reservarTurno();
            try {
                JsonNode respuesta = http.post()
                        .uri(java.net.URI.create(url))
                        .header("x-goog-api-key", cfg.apiKey())
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(cuerpo)
                        .retrieve()
                        .body(JsonNode.class);

                String texto = respuesta == null ? null : respuesta
                        .path("candidates").path(0).path("content").path("parts").path(0).path("text").asText(null);
                int entrada = respuesta == null ? 0 : respuesta.path("usageMetadata").path("promptTokenCount").asInt();
                int salida = respuesta == null ? 0 : respuesta.path("usageMetadata").path("candidatesTokenCount").asInt();
                limitador.registrarLlamada(entrada, salida, grupo.size(), intento - 1);

                if (texto == null || texto.isBlank()) {
                    return new Respuesta(Map.of(), "El modelo no devolvió contenido",
                            intento, intento - 1, entrada, salida);
                }
                log.info("Lectura de facturas: {} documentos en 1 llamada ({} tokens de entrada, {} de salida{})",
                        grupo.size(), entrada, salida, intento > 1 ? ", intento " + intento : "");
                return new Respuesta(parsear(texto), null, intento, intento - 1, entrada, salida);

            } catch (RestClientResponseException e) {
                limitador.devolverTurno();
                int codigo = e.getStatusCode().value();
                if (!REINTENTABLES.contains(codigo) || intento == maxIntentos) {
                    log.warn("Lectura de facturas fallida ({} documentos): HTTP {}", grupo.size(), codigo);
                    return new Respuesta(Map.of(), mensajeDe(codigo), intento, intento - 1, 0, 0);
                }
                Duration espera = esperaTras(e, intento, cfg);
                log.info("Gemini respondió {} ({}); se reintenta en {} s (intento {} de {})",
                        codigo, codigo == 429 ? "demasiadas peticiones" : "servicio ocupado",
                        espera.toSeconds(), intento + 1, maxIntentos);
                LimitadorGemini.dormir(espera);

            } catch (Exception e) {
                limitador.devolverTurno();
                if (intento == maxIntentos) {
                    log.warn("Lectura de facturas fallida ({} documentos): {}", grupo.size(), e.getMessage());
                    return new Respuesta(Map.of(), "No se pudo leer el documento automáticamente",
                            intento, intento - 1, 0, 0);
                }
                LimitadorGemini.dormir(esperaTras(null, intento, cfg));
            }
        }
        return new Respuesta(Map.of(), "No se pudo leer el documento automáticamente", maxIntentos, maxIntentos, 0, 0);
    }

    /** Espera antes del siguiente intento: la que pida Google, o una progresiva con azar. */
    private Duration esperaTras(RestClientResponseException e, int intento, PaycontrolProperties.Gemini cfg) {
        Duration sugerida = e == null ? null : retryDelayDe(e.getResponseBodyAsString());
        long base = cfg.esperaBaseMs() * (1L << (intento - 1));
        long conAzar = base + java.util.concurrent.ThreadLocalRandom.current().nextLong(base / 2 + 1);
        long ms = Math.max(sugerida == null ? 0 : sugerida.toMillis(), conAzar);
        return Duration.ofMillis(Math.min(ms, cfg.esperaMaximaMs()));
    }

    /** Google manda a veces {@code retryDelay: "27s"} dentro del error; conviene hacerle caso. */
    private Duration retryDelayDe(String cuerpo) {
        if (cuerpo == null || cuerpo.isBlank()) {
            return null;
        }
        try {
            JsonNode detalles = objectMapper.readTree(cuerpo).path("error").path("details");
            for (JsonNode d : detalles) {
                String retraso = d.path("retryDelay").asText("");
                if (retraso.endsWith("s")) {
                    return Duration.ofMillis((long) (Double.parseDouble(retraso.substring(0, retraso.length() - 1)) * 1000));
                }
            }
        } catch (Exception ignorada) {
            // Un error sin el detalle esperado no cambia nada: se usa la espera progresiva.
        }
        return null;
    }

    private static String mensajeDe(int codigo) {
        return switch (codigo) {
            case 429 -> "El servicio de lectura está saturado (se superó el límite de peticiones)";
            case 400 -> "El servicio de lectura rechazó el documento";
            case 401, 403 -> "La clave del servicio de lectura no es válida";
            case 500, 502, 503, 504 -> "El servicio de lectura no está disponible en este momento";
            default -> "No se pudo leer el documento automáticamente";
        };
    }

    private Map<String, Object> cuerpo(List<Documento> grupo) {
        List<Map<String, Object>> partes = new ArrayList<>();
        partes.add(Map.of("text", PROMPT));
        for (int i = 0; i < grupo.size(); i++) {
            Documento d = grupo.get(i);
            partes.add(Map.of("text", "PDF " + (i + 1) + ": " + d.nombre()));
            partes.add(Map.of("inline_data", Map.of(
                    "mime_type", d.contentType() == null ? "application/pdf" : d.contentType(),
                    "data", Base64.getEncoder().encodeToString(d.contenido()))));
        }
        return Map.of(
                "contents", List.of(Map.of("parts", partes)),
                "generationConfig", Map.of(
                        "response_mime_type", "application/json",
                        "response_schema", ESQUEMA,
                        "temperature", 0));
    }

    private Map<Integer, List<FacturaLeida>> parsear(String texto) {
        Map<Integer, List<FacturaLeida>> porDocumento = new LinkedHashMap<>();
        try {
            JsonNode array = objectMapper.readTree(limpiar(texto)).path("invoices");
            if (!array.isArray()) {
                return porDocumento;
            }
            for (JsonNode nodo : array) {
                String numero = textoONull(nodo.path("invoice_number").asText(null));
                String documento = textoONull(nodo.path("document").asText(null));
                BigDecimal total = numero(nodo.path("total"));
                if (numero == null && documento == null && (total == null || total.signum() == 0)) {
                    continue;
                }
                int indice = Math.max(nodo.path("file_index").asInt(1), 1);
                porDocumento.computeIfAbsent(indice, k -> new ArrayList<>())
                        .add(new FacturaLeida(numero, total, documento));
            }
        } catch (Exception e) {
            log.warn("La respuesta del modelo no es JSON válido: {}", e.getMessage());
        }
        return porDocumento;
    }

    // ---------------------------------------------------------------------------------
    // Memoria de lo ya leido
    // ---------------------------------------------------------------------------------

    private List<FacturaLeida> enCache(String huella, String modelo) {
        return jdbc.sql("""
                        UPDATE lectura_factura_cache
                        SET usos = usos + 1, ultimo_uso_en = NOW()
                        WHERE huella = :huella AND modelo = :modelo AND version_prompt = :version
                        RETURNING facturas::text
                        """)
                .param("huella", huella)
                .param("modelo", modelo)
                .param("version", VERSION_PROMPT)
                .query(String.class)
                .optional()
                .map(this::desdeJson)
                .orElse(null);
    }

    private void guardarEnCache(String huella, String modelo, int bytes, List<FacturaLeida> facturas) {
        try {
            jdbc.sql("""
                            INSERT INTO lectura_factura_cache (huella, modelo, version_prompt, facturas, bytes)
                            VALUES (:huella, :modelo, :version, CAST(:facturas AS jsonb), :bytes)
                            ON CONFLICT (huella, modelo, version_prompt) DO NOTHING
                            """)
                    .param("huella", huella)
                    .param("modelo", modelo)
                    .param("version", VERSION_PROMPT)
                    .param("facturas", objectMapper.writeValueAsString(facturas))
                    .param("bytes", bytes)
                    .update();
        } catch (Exception e) {
            log.warn("No se pudo memorizar la lectura: {}", e.getMessage());
        }
    }

    private List<FacturaLeida> desdeJson(String json) {
        try {
            return objectMapper.readValue(json, objectMapper.getTypeFactory()
                    .constructCollectionType(List.class, FacturaLeida.class));
        } catch (Exception e) {
            return List.of();
        }
    }

    private static String huella(byte[] contenido) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(contenido));
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 no disponible", e);
        }
    }

    private static String clave(Documento d) {
        return huella(d.contenido()) + '|' + d.nombre();
    }

    private static Lectura fallida(List<Documento> documentos, String motivo) {
        List<LecturaDocumento> lecturas = new ArrayList<>();
        documentos.forEach(d -> lecturas.add(new LecturaDocumento(d.nombre(), List.of(), motivo, false)));
        return new Lectura(lecturas, 0, 0, 0, 0, 0);
    }

    // ---------------------------------------------------------------------------------
    // Normalizacion de valores
    // ---------------------------------------------------------------------------------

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
     * Convierte el total a numero. Aunque el esquema exige un numero, conviene tolerar texto: un
     * "1,234.56" interpretado como 1 falsearia la conciliacion sin avisar.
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
