package com.dpworld.paycontrol.graph;

import com.dpworld.paycontrol.config.PaycontrolProperties;
import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * Localiza documentos (BL/BK) en el libro Excel del cubo y devuelve su Integral.
 *
 * <h2>Indice en memoria en lugar de MATCH</h2>
 *
 * Hasta el 2026-09-14 cada busqueda era un {@code MATCH} remoto. Con un anticipo que concatena
 * varios documentos, dos hojas, variantes sin prefijo y la forma numerica de cada uno, eso son
 * decenas de llamadas por anticipo, y cientos de miles para repasar el historico. Ahora se leen
 * una vez las columnas de busqueda y de resultado de cada hoja (unas 85 000 filas en total, por
 * tramos) y se busca en memoria.
 *
 * <p>Tres consecuencias que se buscaban:
 * <ul>
 *   <li><b>Numero o texto da igual.</b> Los BK numericos de Expo vienen como numero; al indexar
 *       se normalizan a su forma plana ({@code 34311873}), igual que la referencia buscada.</li>
 *   <li><b>No hay fila equivocada posible.</b> La clave del indice es el propio documento, asi
 *       que el Integral devuelto siempre es el de la fila que lo contiene.</li>
 *   <li><b>Buscar muchas variantes cuesta nada</b>, lo que permite probar cada trozo de una
 *       referencia concatenada sin preocuparse por el numero de llamadas.</li>
 * </ul>
 *
 * <h2>Frescura</h2>
 *
 * El indice caduca a los {@code VIGENCIA} minutos. Ademas quien busca puede pedir
 * {@link #recargarSiAntiguo(Duration)} cuando algo no aparece, porque lo normal es que el BL de un
 * anticipo recien registrado se haya anadido al cubo hace poco. Si la recarga falla se sigue
 * usando el indice anterior: uno algo viejo es mejor que ninguno.
 */
@Component
public class ExcelIntegralClient {

    private static final Logger log = LoggerFactory.getLogger(ExcelIntegralClient.class);

    private static final Duration VIGENCIA = Duration.ofMinutes(30);

    /** Filas por peticion. Tramos mas grandes rozan el limite de tamano de respuesta de Excel. */
    private static final int TRAMO = 20_000;

    private static final Duration VIGENCIA_SESION = Duration.ofMinutes(4);

    private static final Pattern ULTIMA_FILA = Pattern.compile("(\\d+)$");

    /** Estados del cubo que invalidan una fila. */
    private static final Pattern CANCELADO = Pattern.compile("(?i)cancelad|anulad");

    private final GraphHttp http;
    private final PaycontrolProperties props;

    private final ConcurrentMap<String, Sesion> sesiones = new ConcurrentHashMap<>();
    private final Object cerrojoCarga = new Object();
    private volatile List<IndiceLibro> indices;
    private volatile Instant cargadoEn;

    private record Sesion(String id, Instant caduca) {
    }

    /** Documento normalizado → Integral, por hoja. */
    private record IndiceLibro(String nombre, Map<String, Map<String, String>> porHoja, int filas) {
    }

    /** Un documento encontrado. */
    public record Encontrado(String integral, String hoja, String libro) {
    }

    public ExcelIntegralClient(GraphHttp http, PaycontrolProperties props) {
        this.http = http;
        this.props = props;
    }

    public boolean habilitado() {
        PaycontrolProperties.Integral cfg = props.integral();
        return cfg != null && cfg.enabled() && configurado(cfg.driveId(), cfg.itemId());
    }

    /**
     * Busca un documento. Prueba primero la hoja que corresponde al tipo de operacion y despues
     * la otra, en el libro principal y luego en el alternativo.
     */
    public Optional<Encontrado> localizar(String documento, boolean exportacionPrimero) {
        if (!habilitado() || documento == null || documento.isBlank()) {
            return Optional.empty();
        }
        List<IndiceLibro> actuales = indicesVigentes();
        PaycontrolProperties.Integral cfg = props.integral();
        List<String> hojas = exportacionPrimero
                ? List.of(cfg.exportSheet(), cfg.importSheet())
                : List.of(cfg.importSheet(), cfg.exportSheet());
        String clave = normalizar(documento);
        for (IndiceLibro libro : actuales) {
            for (String hoja : hojas) {
                String integral = libro.porHoja().getOrDefault(hoja, Map.of()).get(clave);
                if (integral != null) {
                    return Optional.of(new Encontrado(integral, hoja, libro.nombre()));
                }
            }
        }
        return Optional.empty();
    }

    /** Recarga si el indice tiene mas de {@code antiguedad}. Devuelve si hubo recarga. */
    public boolean recargarSiAntiguo(Duration antiguedad) {
        Instant momento = cargadoEn;
        if (momento != null && Instant.now().isBefore(momento.plus(antiguedad))) {
            return false;
        }
        return recargar();
    }

    /**
     * Relee el libro. Devuelve falso si no se pudo; en ese caso se conserva el indice anterior.
     */
    public boolean recargar() {
        if (!habilitado()) {
            return false;
        }
        synchronized (cerrojoCarga) {
            PaycontrolProperties.Integral cfg = props.integral();
            long inicio = System.nanoTime();
            try {
                List<IndiceLibro> nuevos = new ArrayList<>();
                nuevos.add(cargarLibro("principal", cfg.driveId(), cfg.itemId(), cfg));
                if (configurado(cfg.fallbackDriveId(), cfg.fallbackItemId())) {
                    // Por separado: si el alternativo falla se sigue con el principal y con la
                    // ultima lectura buena del alternativo, en lugar de quedarse sin ninguno.
                    try {
                        nuevos.add(cargarLibro("alternativo", cfg.fallbackDriveId(), cfg.fallbackItemId(), cfg));
                    } catch (GraphException | IllegalStateException e) {
                        log.warn("No se pudo leer el libro alternativo del cubo; se conserva la lectura anterior: {}",
                                e.getMessage());
                        if (indices != null) {
                            indices.stream().filter(l -> "alternativo".equals(l.nombre())).forEach(nuevos::add);
                        }
                    }
                }
                indices = List.copyOf(nuevos);
                cargadoEn = Instant.now();
                log.info("Indice del cubo cargado en {} ms: {}", (System.nanoTime() - inicio) / 1_000_000,
                        nuevos.stream().map(l -> l.nombre() + "=" + l.filas() + " filas").toList());
                return true;
            } catch (GraphException | IllegalStateException e) {
                log.warn("No se pudo cargar el indice del cubo ({} ms): {}",
                        (System.nanoTime() - inicio) / 1_000_000, e.getMessage());
                return false;
            }
        }
    }

    /** Momento de la ultima carga correcta, o nulo si nunca se cargo. */
    public Instant cargadoEn() {
        return cargadoEn;
    }

    /** Si hay un indice utilizable (cargado alguna vez), aunque este caducado. */
    public boolean disponible() {
        return indices != null;
    }

    private List<IndiceLibro> indicesVigentes() {
        Instant momento = cargadoEn;
        if (indices == null || momento == null || Instant.now().isAfter(momento.plus(VIGENCIA))) {
            recargar();
        }
        return indices == null ? List.of() : indices;
    }

    private IndiceLibro cargarLibro(String nombre, String driveId, String itemId, PaycontrolProperties.Integral cfg) {
        Map<String, String> cabeceras = cabecerasDeSesion(driveId, itemId);
        try {
            return leerLibro(nombre, driveId, itemId, cfg, cabeceras);
        } catch (GraphException e) {
            // Una sesion caducada no debe costar el indice: se repite una vez sin ella.
            if (sesiones.remove(clave(driveId, itemId)) != null) {
                log.debug("Sesion del libro rechazada ({}); se repite sin sesion", e.getMessage());
                return leerLibro(nombre, driveId, itemId, cfg, Map.of());
            }
            throw e;
        }
    }

    private IndiceLibro leerLibro(String nombre, String driveId, String itemId, PaycontrolProperties.Integral cfg,
                                  Map<String, String> cabeceras) {
        Map<String, Map<String, String>> porHoja = new LinkedHashMap<>();
        int filas = 0;
        for (String hoja : List.of(cfg.exportSheet(), cfg.importSheet())) {
            int ultima = ultimaFila(driveId, itemId, hoja, cabeceras);
            Map<String, String> indice = new HashMap<>(ultima * 2);
            Map<String, Integer> prioridades = new HashMap<>(ultima * 2);
            // Desde la fila 2: la 1 es la cabecera.
            for (int desde = 2; desde <= ultima; desde += TRAMO) {
                int hasta = Math.min(desde + TRAMO - 1, ultima);
                JsonNode documentos = valores(driveId, itemId, hoja, cfg.lookupColumn(), desde, hasta, cabeceras);
                JsonNode integrales = valores(driveId, itemId, hoja, cfg.resultColumn(), desde, hasta, cabeceras);
                JsonNode estados = valores(driveId, itemId, hoja, cfg.statusColumn(), desde, hasta, cabeceras);
                for (int i = 0; i < documentos.size(); i++) {
                    String documento = normalizar(documentos.path(i).path(0));
                    String integral = integrales.path(i).path(0).asText("").trim();
                    String estado = estados.path(i).path(0).asText("").trim();
                    if (documento.isEmpty() || integral.isEmpty() || CANCELADO.matcher(estado).find()) {
                        continue;
                    }
                    // Medido el 2026-09-14: PER8770050A tiene E25-450795 "Cancelado" y, mas abajo,
                    // E25-450833 "Activo". MATCH devolvia la primera, la cancelada. Ahora una fila
                    // Activo gana a cualquier otra, y a igual estado gana la mas reciente (las filas
                    // se recorren en orden, asi que basta con sobrescribir).
                    int prioridad = "ACTIVO".equalsIgnoreCase(estado) ? 2 : 1;
                    Integer previa = prioridades.get(documento);
                    if (previa == null || prioridad >= previa) {
                        indice.put(documento, integral);
                        prioridades.put(documento, prioridad);
                    }
                }
            }
            porHoja.put(hoja, Map.copyOf(indice));
            filas += Math.max(ultima - 1, 0);
        }
        return new IndiceLibro(nombre, porHoja, filas);
    }

    private JsonNode valores(String driveId, String itemId, String hoja, String columna, int desde, int hasta,
                             Map<String, String> cabeceras) {
        URI url = base(driveId, itemId)
                .pathSegment("workbook", "worksheets", hoja)
                .path("/range(address='" + columna + desde + ":" + columna + hasta + "')")
                .queryParam("$select", "values")
                .build()
                .toUri();
        JsonNode respuesta = http.get(url, TokenAudience.GRAPH, cabeceras);
        JsonNode valores = respuesta == null ? null : respuesta.path("values");
        if (valores == null || !valores.isArray()) {
            throw new IllegalStateException("El libro no devolvio valores para " + hoja + "!" + columna + desde);
        }
        return valores;
    }

    private int ultimaFila(String driveId, String itemId, String hoja, Map<String, String> cabeceras) {
        URI url = base(driveId, itemId)
                .pathSegment("workbook", "worksheets", hoja)
                .path("/usedRange(valuesOnly=true)")
                // Solo la direccion: sin $select devolveria tambien todos los valores de la hoja.
                .queryParam("$select", "address")
                .build()
                .toUri();
        JsonNode respuesta = http.get(url, TokenAudience.GRAPH, cabeceras);
        String direccion = respuesta == null ? "" : respuesta.path("address").asText("");
        Matcher m = ULTIMA_FILA.matcher(direccion);
        if (!m.find()) {
            throw new IllegalStateException("No se pudo medir el rango usado de " + hoja + ": '" + direccion + "'");
        }
        return Integer.parseInt(m.group(1));
    }

    /** Sesion reutilizable del libro, o ninguna cabecera si no se pudo abrir. */
    private Map<String, String> cabecerasDeSesion(String driveId, String itemId) {
        String clave = clave(driveId, itemId);
        Sesion vigente = sesiones.get(clave);
        Instant ahora = Instant.now();
        if (vigente != null && ahora.isBefore(vigente.caduca())) {
            sesiones.put(clave, new Sesion(vigente.id(), ahora.plus(VIGENCIA_SESION)));
            return Map.of("workbook-session-id", vigente.id());
        }
        try {
            URI url = base(driveId, itemId).pathSegment("workbook", "createSession").build().toUri();
            JsonNode respuesta = http.post(url, Map.of("persistChanges", false), TokenAudience.GRAPH);
            String id = respuesta == null ? null : respuesta.path("id").asText(null);
            if (id == null || id.isBlank()) {
                return Map.of();
            }
            sesiones.put(clave, new Sesion(id, ahora.plus(VIGENCIA_SESION)));
            return Map.of("workbook-session-id", id);
        } catch (GraphException e) {
            log.debug("No se pudo abrir sesion en el libro; se consulta sin ella: {}", e.getMessage());
            return Map.of();
        }
    }

    /** Mayusculas, espacios colapsados y los numeros en su forma plana (34311873, no 3.4311873E7). */
    static String normalizar(JsonNode celda) {
        if (celda == null || celda.isNull() || celda.isMissingNode()) {
            return "";
        }
        if (celda.isNumber()) {
            return new BigDecimal(celda.asText()).stripTrailingZeros().toPlainString();
        }
        return normalizar(celda.asText(""));
    }

    static String normalizar(String texto) {
        return texto == null ? "" : texto.trim().replaceAll("\\s+", " ").toUpperCase(Locale.ROOT);
    }

    private static boolean configurado(String driveId, String itemId) {
        return driveId != null && !driveId.isBlank() && itemId != null && !itemId.isBlank();
    }

    private UriComponentsBuilder base(String driveId, String itemId) {
        return UriComponentsBuilder.fromUriString(props.graph().graphBaseUrl())
                .pathSegment("drives", driveId, "items", itemId);
    }

    private static String clave(String driveId, String itemId) {
        return driveId + "|" + itemId;
    }
}
