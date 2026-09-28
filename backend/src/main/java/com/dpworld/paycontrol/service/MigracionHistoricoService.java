package com.dpworld.paycontrol.service;

import com.dpworld.paycontrol.config.PaycontrolProperties;
import com.dpworld.paycontrol.graph.SharePointListClient;
import com.dpworld.paycontrol.graph.SharePointRestClient;
import com.dpworld.paycontrol.security.AuditService;
import com.dpworld.paycontrol.security.AuthenticatedUser;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * Migracion de anticipos rendidos a Historico_Anticipos (docs/specs/migracion-historico.md).
 *
 * <p>Fase 1: la <b>simulacion</b>. Recorre lo que habria que migrar sin escribir nada en
 * SharePoint: cuenta versiones y adjuntos, detecta lo que ya se sabe que daria problemas y estima
 * la duracion. Deja un lote con un evento por anticipo, que es el reporte. Las fases siguientes
 * (piloto, copia completa, nocturna, retiro) se anaden sobre este mismo esquema de lotes.
 *
 * <p>Una sola operacion a la vez y en un hilo propio: son miles de llamadas a Microsoft y en
 * paralelo solo se llegaria antes a los limites de Graph.
 */
@Service
public class MigracionHistoricoService {

    private static final Logger log = LoggerFactory.getLogger(MigracionHistoricoService.class);

    static final String ESTADO_RENDIDO = "Rendido a contabilidad";
    /**
     * Lo que se mueve al historico: lo rendido y, desde la fase 7 de las observaciones del 22/09,
     * tambien lo anulado y lo aplicado. Los tres son estados terminales.
     */
    static final Set<String> ESTADOS_MIGRABLES = Set.of(ESTADO_RENDIDO, "Anulado", "Aplicado");

    private static final List<String> CAMPOS_ORIGEN = List.of(
            "Estado", "C_x00f3_digoAnticipo", "Attachments", "Tipodeoperaci_x00f3_n", "Status_aprob", "Sede");

    /** Columnas de eleccion cuyo valor actual se compara con las opciones del historico. */
    private static final List<String> ELECCIONES = List.of("Estado", "Status_aprob", "Tipodeoperaci_x00f3_n", "Sede");

    /**
     * Supuestos de la estimacion. Por anticipo: crear el elemento y fijar sus datos de sistema (2
     * llamadas), cerrar (1), una por version reproducida y tres por adjunto (listar, descargar,
     * subir). Escribir cuesta mas que leer; el piloto sustituira esto por tiempos medidos.
     */
    private static final int LLAMADAS_FIJAS = 3;
    private static final int LLAMADAS_POR_ADJUNTO = 3;
    private static final double ESCRITURA_SOBRE_LECTURA = 1.5;

    private static final Duration VIGENCIA_PREPARACION = Duration.ofMinutes(1);

    /**
     * Cuando se cae la conexion con Microsoft, el lote se para en vez de seguir quemando la cola.
     *
     * <p>El 20/09 una caida de red a las 16:47 dejo 2 322 anticipos «con error» en cuatro horas:
     * cada uno fallaba al instante en la primera lectura. Ahora cada anticipo se reintenta tras una
     * espera y, si fallan varios seguidos por lo mismo, el lote se detiene y el resto queda
     * pendiente para el siguiente intento.
     */
    private static final int FALLOS_SEGUIDOS_MAX = 10;
    private static final List<Duration> ESPERAS_REINTENTO = List.of(Duration.ofSeconds(30), Duration.ofSeconds(120));

    private final SharePointListClient listas;
    private final SharePointRestClient rest;
    private final PreparacionHistorico preparacion;
    private final JdbcClient jdbc;
    private final AuditService audit;
    private final ObjectMapper json;
    private final PaycontrolProperties props;

    private final ExecutorService ejecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "migracion-historico");
        t.setDaemon(true);
        return t;
    });

    private final AtomicBoolean enCurso = new AtomicBoolean(false);
    private final AtomicBoolean cancelar = new AtomicBoolean(false);
    private final AtomicInteger total = new AtomicInteger();
    private final AtomicInteger procesados = new AtomicInteger();
    private volatile Long loteActual;
    private volatile String tipoActual;
    private volatile String fase;
    private volatile Instant inicioActual;
    private volatile PreparacionCache preparacionCache;

    private final DocumentoService documentos;

    public MigracionHistoricoService(SharePointListClient listas, SharePointRestClient rest,
                                     PreparacionHistorico preparacion, JdbcClient jdbc, AuditService audit,
                                     ObjectMapper json, PaycontrolProperties props, DocumentoService documentos) {
        this.documentos = documentos;
        this.listas = listas;
        this.rest = rest;
        this.preparacion = preparacion;
        this.jdbc = jdbc;
        this.audit = audit;
        this.json = json;
        this.props = props;
    }

    // ---------------------------------------------------------------------------------
    // Lo que ve el panel
    // ---------------------------------------------------------------------------------

    /** @param fase LEYENDO_LISTAS o REVISANDO mientras corre; nulo si no hay nada en curso */
    public record Progreso(boolean enCurso, Long loteId, String tipo, String fase, int total, int procesados,
                           Instant inicio) {
    }

    public record Lote(long id, String tipo, String iniciadoPor, String estado, Instant inicio, Instant fin,
                       JsonNode contadores, String mensaje) {
    }

    /** @param error si no se pudo leer la lista historica, el motivo; el resto de campos queda vacio */
    public record Preparacion(List<String> columnasFaltantes, int limiteVersiones, boolean versionado,
                              boolean lista, String error) {
    }

    public record Estado(Progreso progreso, Preparacion preparacion, List<Lote> lotes) {
    }

    public record Evento(long origenSpId, String resultado, JsonNode detalle, Instant creadoEn) {
    }

    public record PaginaEventos(List<Evento> items, long total, Map<String, Long> porResultado) {
    }

    private record PreparacionCache(Preparacion valor, Instant leida) {
    }

    public Estado estado() {
        return new Estado(progreso(), preparacion(), lotes());
    }

    public Progreso progreso() {
        return new Progreso(enCurso.get(), loteActual, tipoActual, fase, total.get(), procesados.get(), inicioActual);
    }

    private Preparacion preparacion() {
        PreparacionCache c = preparacionCache;
        if (c != null && Instant.now().isBefore(c.leida().plus(VIGENCIA_PREPARACION))) {
            return c.valor();
        }
        Preparacion p;
        try {
            PreparacionHistorico.Estado e = preparacion.estado();
            p = new Preparacion(e.columnasFaltantes(), e.limiteVersiones(), e.versionado(), e.lista(), null);
        } catch (Exception e) {
            p = new Preparacion(List.of(), 0, false, false, "No se pudo leer la lista histórica: " + e.getMessage());
        }
        preparacionCache = new PreparacionCache(p, Instant.now());
        return p;
    }

    public List<Lote> lotes() {
        return jdbc.sql("""
                        SELECT id, tipo, iniciado_por, estado, inicio, fin, contadores::text AS contadores, mensaje
                        FROM migracion_lote ORDER BY id DESC LIMIT 20
                        """)
                .query((rs, n) -> new Lote(rs.getLong("id"), rs.getString("tipo"), rs.getString("iniciado_por"),
                        rs.getString("estado"), instante(rs.getTimestamp("inicio")), instante(rs.getTimestamp("fin")),
                        leerJson(rs.getString("contadores")), rs.getString("mensaje")))
                .list();
    }

    public PaginaEventos eventos(long loteId, String resultado, int pagina, int tamano) {
        String filtro = resultado == null ? "" : resultado;
        int limite = Math.min(Math.max(tamano, 1), 200);
        List<Evento> items = jdbc.sql("""
                        SELECT origen_sp_id, resultado, detalle::text AS detalle, creado_en FROM migracion_evento
                        WHERE lote_id = :lote AND (:resultado = '' OR resultado = :resultado)
                        ORDER BY origen_sp_id LIMIT :limite OFFSET :desde
                        """)
                .param("lote", loteId)
                .param("resultado", filtro)
                .param("limite", limite)
                .param("desde", (long) Math.max(pagina, 0) * limite)
                .query((rs, n) -> new Evento(rs.getLong("origen_sp_id"), rs.getString("resultado"),
                        leerJson(rs.getString("detalle")), instante(rs.getTimestamp("creado_en"))))
                .list();
        long totalEventos = jdbc.sql("""
                        SELECT COUNT(*) FROM migracion_evento
                        WHERE lote_id = :lote AND (:resultado = '' OR resultado = :resultado)
                        """)
                .param("lote", loteId)
                .param("resultado", filtro)
                .query(Long.class)
                .single();
        Map<String, Long> porResultado = new LinkedHashMap<>();
        jdbc.sql("SELECT resultado, COUNT(*) AS n FROM migracion_evento WHERE lote_id = :lote GROUP BY resultado ORDER BY resultado")
                .param("lote", loteId)
                .query(rs -> {
                    porResultado.put(rs.getString("resultado"), rs.getLong("n"));
                });
        return new PaginaEventos(items, totalEventos, porResultado);
    }

    /** Reporte del lote en CSV (punto y coma, UTF-8 con BOM: lo abre bien el Excel en español). */
    public byte[] reporteCsv(long loteId) {
        StringBuilder sb = new StringBuilder("﻿");
        sb.append("ID origen;Código;Resultado;ID histórico;Versiones;Versiones copiadas;Adjuntos;Adjuntos copiados;Problemas;Avisos\r\n");
        jdbc.sql("SELECT origen_sp_id, resultado, detalle::text AS detalle FROM migracion_evento WHERE lote_id = :lote ORDER BY origen_sp_id")
                .param("lote", loteId)
                .query(rs -> {
                    JsonNode d = leerJson(rs.getString("detalle"));
                    sb.append(rs.getLong("origen_sp_id")).append(';')
                            .append(celda(d == null ? "" : d.path("codigo").asText(""))).append(';')
                            .append(rs.getString("resultado")).append(';')
                            .append(d == null ? "" : d.path("historicoId").asText("")).append(';')
                            .append(d == null ? "" : d.path("versiones").asText("")).append(';')
                            .append(d == null ? "" : d.path("versionesCopiadas").asText("")).append(';')
                            .append(d == null ? "" : d.path("adjuntos").asText("")).append(';')
                            .append(d == null ? "" : d.path("adjuntosCopiados").asText("")).append(';')
                            .append(celda(unir(d, "problemas"))).append(';')
                            .append(celda(unir(d, "avisos"))).append("\r\n");
                });
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    // ---------------------------------------------------------------------------------
    // Simulacion (Fase 1)
    // ---------------------------------------------------------------------------------

    public Progreso simular(AuthenticatedUser admin) {
        if (!enCurso.compareAndSet(false, true)) {
            throw new ReglaNegocioException("Ya hay una operación de migración en curso");
        }
        try {
            cancelar.set(false);
            total.set(0);
            procesados.set(0);
            long lote = crearLote("SIMULACION", admin.email());
            loteActual = lote;
            tipoActual = "SIMULACION";
            fase = "LEYENDO_LISTAS";
            inicioActual = Instant.now();
            audit.ok(admin.email(), "HISTORICO_SIMULACION_INICIADA", "historico/lote/" + lote, Map.of());
            ejecutor.execute(() -> simular(lote, admin.email()));
        } catch (RuntimeException e) {
            enCurso.set(false);
            throw e;
        }
        return progreso();
    }

    public Progreso detener() {
        if (enCurso.get()) {
            cancelar.set(true);
        }
        return progreso();
    }

    private void simular(long lote, String actor) {
        long inicio = System.nanoTime();
        String estadoFinal = "TERMINADO";
        String mensaje = null;
        int listos = 0;
        int conProblemas = 0;
        int yaMigrados = 0;
        long versionesTotal = 0;
        int versionesMax = 0;
        long anticipoVersionesMax = 0;
        long adjuntosTotal = 0;
        int expedientesAbiertos = 0;
        long llamadasEstimadas = 0;
        long msLecturas = 0;
        long lecturas = 0;
        try {
            String origen = props.graph().lists().anticipos();
            String historico = props.graph().lists().historico();

            List<JsonNode> rendidos = new ArrayList<>();
            String siguiente = null;
            do {
                SharePointListClient.Pagina p = listas.listarElementosConCampos(origen, CAMPOS_ORIGEN, siguiente);
                for (JsonNode item : p.elementos()) {
                    if (ESTADOS_MIGRABLES.contains(item.path("fields").path("Estado").asText(""))) {
                        rendidos.add(item);
                    }
                }
                siguiente = p.siguienteEnlace();
            } while (siguiente != null && !siguiente.isBlank() && !cancelar.get());
            rendidos.sort(Comparator.comparingLong(i -> Long.parseLong(i.path("id").asText())));

            Set<Long> enHistorico = idsOrigenEnHistorico(historico);
            Map<String, SharePointListClient.Eleccion> elecciones = listas.eleccionesDe(historico);
            Set<Long> abiertos = new HashSet<>(jdbc.sql("SELECT anticipo_sp_id FROM expediente WHERE estado <> 'CERRADO'")
                    .query(Long.class).list());
            int limite = preparacion.estado().limiteVersiones();

            total.set(rendidos.size());
            fase = "REVISANDO";
            for (JsonNode item : rendidos) {
                if (cancelar.get()) {
                    estadoFinal = "DETENIDO";
                    break;
                }
                long id = Long.parseLong(item.path("id").asText());
                JsonNode f = item.path("fields");
                Map<String, Object> detalle = new LinkedHashMap<>();
                detalle.put("codigo", f.path("C_x00f3_digoAnticipo").asText(null));
                List<String> problemas = new ArrayList<>();
                List<String> avisos = new ArrayList<>();
                String resultado;

                if (enHistorico.contains(id)) {
                    resultado = "YA_MIGRADO";
                    yaMigrados++;
                } else {
                    int versiones = 1;
                    try {
                        long t = System.nanoTime();
                        versiones = rest.contarVersiones(origen, id);
                        msLecturas += ms(t);
                        lecturas++;
                        if (versiones > limite) {
                            problemas.add("Tiene " + versiones + " versiones y el histórico guarda " + limite
                                    + ": se perderían las más antiguas");
                        }
                    } catch (Exception e) {
                        problemas.add("No se pudo leer su historial de versiones: " + e.getMessage());
                    }
                    detalle.put("versiones", versiones);
                    versionesTotal += versiones;
                    if (versiones > versionesMax) {
                        versionesMax = versiones;
                        anticipoVersionesMax = id;
                    }

                    int adjuntos = 0;
                    if (f.path("Attachments").asBoolean(false)) {
                        try {
                            long t = System.nanoTime();
                            adjuntos = rest.listarAdjuntosDe(origen, id).size();
                            msLecturas += ms(t);
                            lecturas++;
                        } catch (Exception e) {
                            problemas.add("No se pudieron listar sus adjuntos: " + e.getMessage());
                        }
                    }
                    detalle.put("adjuntos", adjuntos);
                    adjuntosTotal += adjuntos;

                    // Solo es problema si el historico no admite valores propios en esa columna: la
                    // lista de trabajo si los admite, y la preparacion del piloto iguala la marca.
                    for (String columna : ELECCIONES) {
                        String valor = f.path(columna).asText("");
                        SharePointListClient.Eleccion eleccion = elecciones.get(columna);
                        if (!valor.isBlank() && eleccion != null && !eleccion.admite(valor)) {
                            problemas.add("El valor «" + valor + "» de " + columna + " no es una opción del histórico");
                        }
                    }
                    if (abiertos.contains(id)) {
                        avisos.add("Expediente de PayControl abierto: se migra igual (decisión D2)");
                        expedientesAbiertos++;
                    }
                    llamadasEstimadas += LLAMADAS_FIJAS + versiones + (long) LLAMADAS_POR_ADJUNTO * adjuntos;

                    if (problemas.isEmpty()) {
                        resultado = "LISTO";
                        listos++;
                    } else {
                        resultado = "CON_PROBLEMAS";
                        conProblemas++;
                    }
                }
                detalle.put("problemas", problemas);
                detalle.put("avisos", avisos);
                registrarEvento(lote, id, resultado, detalle);

                if (procesados.incrementAndGet() % 50 == 0) {
                    guardarContadores(lote, contadores(listos, conProblemas, yaMigrados, versionesTotal, versionesMax,
                            anticipoVersionesMax, adjuntosTotal, expedientesAbiertos, llamadasEstimadas, msLecturas, lecturas));
                }
            }
        } catch (Exception e) {
            estadoFinal = "FALLIDO";
            mensaje = "La simulación se interrumpió: " + e.getMessage();
            log.warn("Simulacion de migracion {} interrumpida: {}", lote, e.getMessage());
        } finally {
            Map<String, Object> c = contadores(listos, conProblemas, yaMigrados, versionesTotal, versionesMax,
                    anticipoVersionesMax, adjuntosTotal, expedientesAbiertos, llamadasEstimadas, msLecturas, lecturas);
            cerrarLote(lote, estadoFinal, c, mensaje);
            log.info("Simulacion de migracion {} {} en {} s: {}", lote, estadoFinal,
                    (System.nanoTime() - inicio) / 1_000_000_000, c);
            audit.ok(actor, "HISTORICO_SIMULACION_TERMINADA", "historico/lote/" + lote, Map.of("estado", estadoFinal));
            fase = null;
            enCurso.set(false);
        }
    }

    private Map<String, Object> contadores(int listos, int conProblemas, int yaMigrados, long versionesTotal,
                                           int versionesMax, long anticipoVersionesMax, long adjuntosTotal,
                                           int expedientesAbiertos, long llamadasEstimadas, long msLecturas,
                                           long lecturas) {
        Map<String, Object> c = new LinkedHashMap<>();
        c.put("revisados", procesados.get());
        c.put("pendientes", listos + conProblemas);
        c.put("listos", listos);
        c.put("conProblemas", conProblemas);
        c.put("yaMigrados", yaMigrados);
        c.put("versionesTotal", versionesTotal);
        c.put("versionesMax", versionesMax);
        c.put("anticipoVersionesMax", anticipoVersionesMax);
        c.put("adjuntosTotal", adjuntosTotal);
        c.put("expedientesAbiertos", expedientesAbiertos);
        if (lecturas > 0) {
            double msPorLlamada = (double) msLecturas / lecturas;
            c.put("msPorLectura", Math.round(msPorLlamada));
            c.put("horasEstimadas", Math.round(llamadasEstimadas * msPorLlamada * ESCRITURA_SOBRE_LECTURA / 360_000.0) / 10.0);
        }
        return c;
    }

    /** IDs de origen que ya tienen elemento en el historico (columna ID_Origen). */
    private Set<Long> idsOrigenEnHistorico(String historico) {
        Set<Long> ids = new HashSet<>();
        String siguiente = null;
        do {
            SharePointListClient.Pagina p = listas.listarElementosConCampos(historico, List.of("ID_Origen"), siguiente);
            for (JsonNode item : p.elementos()) {
                JsonNode v = item.path("fields").path("ID_Origen");
                if (v.isNumber() || (v.isTextual() && !v.asText().isBlank())) {
                    ids.add(v.asLong());
                }
            }
            siguiente = p.siguienteEnlace();
        } while (siguiente != null && !siguiente.isBlank());
        return ids;
    }

    // ---------------------------------------------------------------------------------
    // Piloto (Fase 2) y motor de migracion por anticipo
    // ---------------------------------------------------------------------------------

    /** Tamano del piloto (D5): 5 antiguos y 5 entre recientes y de antiguedad media. */
    static final int TAMANO_PILOTO = 10;

    /** Valores de «Tipo de operacion» que el piloto tiene que cubrir (simulacion del 19/09/2026). */
    private static final List<String> VALORES_A_PROBAR = List.of("Marítimo", "Aéreo", "No aplica");

    private static final Set<String> NO_REPRODUCIBLES = Set.of("ContentType", "Attachments");
    private static final Set<String> TIPOS_REPRODUCIBLES =
            Set.of("text", "number", "currency", "boolean", "dateTime", "choice", "personOrGroup");

    /** Formato que acepta ValidateUpdateListItem en este sitio (en-US, al minuto): banco del 18/09. */
    private static final DateTimeFormatter FORMATO_SITIO = DateTimeFormatter.ofPattern("M/d/yyyy h:mm a", Locale.US);

    /** Llamadas por adjunto en la migracion real: listar, descargar, subir y dos tamanos. */
    private static final int LLAMADAS_POR_ADJUNTO_MIGRACION = 5;

    private final AtomicLong llamadas = new AtomicLong();

    /** Lo que se resuelve una vez por lote. {@code tipos}: columnas reproducibles → tipo. */
    private record Contexto(long lote, String etiquetaLote, String origen, String historico, ZoneId zona,
                            Map<String, String> tipos) {

        String fecha(Instant instante) {
            return FORMATO_SITIO.format(instante.atZone(zona));
        }
    }

    /** Una version del origen, con sus valores por nombre interno. */
    private record Version(String etiqueta, Map<String, JsonNode> valores, Instant modificado, JsonNode editor,
                           JsonNode autor) {
    }

    private record Resultado(String resultado, int versionesCopiadas, int adjuntosCopiados, boolean transitorio) {

        Resultado(String resultado, int versionesCopiadas, int adjuntosCopiados) {
            this(resultado, versionesCopiadas, adjuntosCopiados, false);
        }
    }

    private record Control(String estado, Long historicoId) {
    }

    public Progreso piloto(AuthenticatedUser admin) {
        return piloto(admin.email());
    }

    /**
     * Fase 3: copia todo lo que quede pendiente segun la ultima simulacion.
     *
     * <p>Lo ya migrado no se vuelve a tocar y lo que fallo se retoma donde se quedo, asi que
     * detener y relanzar es seguro: no duplica.
     */
    public Progreso migrarTodo(AuthenticatedUser admin) {
        return migrarTodo(admin.email());
    }

    public Progreso migrarTodo(String actor) {
        marcarDesfases();
        List<Long> seleccion = seleccionarPendientes();
        return iniciar("COMPLETA", actor, lote -> ejecutarLote(lote, actor, seleccion));
    }

    /** Solo los que quedaron a medias o fallaron en un lote anterior. */
    public Progreso reintentarFallidos(AuthenticatedUser admin) {
        return reintentarFallidos(admin.email());
    }

    public Progreso reintentarFallidos(String actor) {
        List<Long> seleccion = jdbc.sql("""
                        SELECT origen_sp_id FROM migracion_item WHERE estado NOT IN ('COMPLETO', 'OMITIDO')
                        UNION
                        SELECT e.origen_sp_id FROM migracion_evento e
                        WHERE e.resultado = 'ERROR'
                          AND NOT EXISTS (SELECT 1 FROM migracion_item m
                                          WHERE m.origen_sp_id = e.origen_sp_id
                                            AND m.estado IN ('COMPLETO', 'OMITIDO'))
                        ORDER BY 1
                        """)
                .query(Long.class).list();
        if (seleccion.isEmpty()) {
            throw new ReglaNegocioException("No hay anticipos fallidos que reintentar");
        }
        return iniciar("REINTENTO", actor, lote -> ejecutarLote(lote, actor, seleccion));
    }

    /**
     * Pendientes de la ultima simulacion terminada, del mas antiguo al mas reciente y sin los que
     * ya estan completos. Se anaden los que fallaron aunque la simulacion no los listara, y los que
     * pasaron a «Rendido a contabilidad» despues de ella.
     *
     * <p>Estos ultimos faltaban: rendidos despues de simular, no los veia nadie y «Migrar todo»
     * decia que no quedaba nada (26/09/2026). Tomarlos sin volver a simular es seguro porque
     * {@link #migrarUno} relee cada anticipo en SharePoint, lo omite si ya no esta rendido y no
     * copia dos veces lo ya completo; la simulacion solo informa.
     */
    List<Long> seleccionarPendientes() {
        Long simulacion = jdbc.sql("SELECT max(id) FROM migracion_lote WHERE tipo = 'SIMULACION' AND estado = 'TERMINADO'")
                .query(Long.class).optional().orElse(null);
        if (simulacion == null) {
            throw new ReglaNegocioException("Antes de la copia completa hay que completar una simulación");
        }
        List<Long> ids = jdbc.sql("""
                        SELECT e.origen_sp_id
                        FROM migracion_evento e
                        WHERE e.lote_id = :sim AND e.resultado IN ('LISTO', 'CON_PROBLEMAS')
                          AND NOT EXISTS (SELECT 1 FROM migracion_item m
                                          WHERE m.origen_sp_id = e.origen_sp_id AND m.estado = 'COMPLETO')
                        UNION
                        SELECT m.origen_sp_id FROM migracion_item m WHERE m.estado NOT IN ('COMPLETO', 'OMITIDO')
                        UNION
                        SELECT a.sp_id FROM anticipo a
                        WHERE a.estado IN (:estados)
                          AND a.archivado_en IS NULL
                          -- Una anulacion recien hecha aun se puede deshacer: no se mueve todavia.
                          AND NOT EXISTS (SELECT 1 FROM anulacion n
                                          WHERE n.anticipo_sp_id = a.sp_id AND n.deshecho_en IS NULL
                                            AND n.anulado_en > NOW() - INTERVAL '5 minutes')
                          AND NOT EXISTS (SELECT 1 FROM migracion_evento e
                                          WHERE e.lote_id = :sim AND e.origen_sp_id = a.sp_id)
                          AND NOT EXISTS (SELECT 1 FROM migracion_item m
                                          WHERE m.origen_sp_id = a.sp_id AND m.estado = 'COMPLETO')
                        ORDER BY 1
                        """)
                .param("sim", simulacion)
                .param("estados", ESTADOS_MIGRABLES)
                .query(Long.class).list();
        if (ids.isEmpty()) {
            throw new ReglaNegocioException("No queda nada pendiente de migrar: todo lo rendido a contabilidad ya "
                    + "está en el histórico");
        }
        return ids;
    }

    /** Mismo piloto, con el actor ya resuelto (lo usan las tareas sin sesion). */
    public Progreso piloto(String actor) {
        List<Long> seleccion = seleccionarPiloto();
        return iniciar("PILOTO", actor, lote -> ejecutarLote(lote, actor, seleccion));
    }

    // ---------------------------------------------------------------------------------
    // Fase 7: desfases y retiro del origen (docs/specs/migracion-historico.md, 7.5)
    // ---------------------------------------------------------------------------------

    /** Cuantos hay en cada punto del camino hacia el retiro. */
    public record EstadoRetiro(int listos, int desfase, int retirados, int sinCopiar) {
    }

    /**
     * Marca como DESFASE las copias cuyo origen cambio despues de copiarlas. No se retiran hasta
     * ponerse al dia: «Migrar todo lo pendiente» las retoma y el historico recibe los cambios
     * (RF-13). El 28/09/2026 habia 271, modificadas fuera de PayControl despues de copiarlas.
     */
    public int marcarDesfases() {
        int n = jdbc.sql("""
                        UPDATE migracion_item m SET estado = 'DESFASE', actualizado_en = NOW()
                        FROM anticipo a
                        WHERE a.sp_id = m.origen_sp_id AND m.estado = 'COMPLETO' AND m.retirado_en IS NULL
                          AND a.archivado_en IS NULL
                          AND a.sp_modified > m.origen_modificado + INTERVAL '1 second'
                        """)
                .update();
        if (n > 0) {
            log.info("Copias en el historico desfasadas respecto del origen: {}", n);
        }
        return n;
    }

    public EstadoRetiro estadoRetiro() {
        marcarDesfases();
        int listos = seleccionarRetirables().size();
        int desfase = jdbc.sql("SELECT COUNT(*) FROM migracion_item WHERE estado = 'DESFASE' AND retirado_en IS NULL")
                .query(Integer.class).single();
        int retirados = jdbc.sql("SELECT COUNT(*) FROM migracion_item WHERE retirado_en IS NOT NULL")
                .query(Integer.class).single();
        int sinCopiar = jdbc.sql("""
                        SELECT COUNT(*) FROM anticipo a
                        WHERE a.estado IN (:estados) AND a.archivado_en IS NULL
                          AND NOT EXISTS (SELECT 1 FROM migracion_item m
                                          WHERE m.origen_sp_id = a.sp_id AND m.estado IN ('COMPLETO', 'DESFASE'))
                        """)
                .param("estados", ESTADOS_MIGRABLES)
                .query(Integer.class).single();
        return new EstadoRetiro(listos, desfase, retirados, sinCopiar);
    }

    /**
     * Retira del origen lo verificado: lo envia a la papelera de reciclaje del sitio (recuperable
     * 93 dias). Pide escribir RETIRAR: es la unica operacion de toda la migracion que quita algo
     * de la lista de trabajo.
     */
    public Progreso retirar(AuthenticatedUser admin, String confirmacion) {
        if (confirmacion == null || !"RETIRAR".equals(confirmacion.trim())) {
            throw new ReglaNegocioException("Para retirar del origen escriba RETIRAR");
        }
        marcarDesfases();
        List<Long> seleccion = seleccionarRetirables();
        if (seleccion.isEmpty()) {
            throw new ReglaNegocioException("No hay nada verificado que retirar del origen");
        }
        return iniciar("RETIRO", admin.email(), lote -> retirarLote(lote, admin.email(), seleccion));
    }

    /**
     * Copiados, al dia con el origen, terminados y fuera del plazo para deshacer una anulacion.
     * La comprobacion definitiva se repite contra SharePoint uno a uno al retirar.
     */
    List<Long> seleccionarRetirables() {
        return jdbc.sql("""
                        SELECT m.origen_sp_id FROM migracion_item m
                        JOIN anticipo a ON a.sp_id = m.origen_sp_id
                        WHERE m.estado IN ('COMPLETO', 'DESFASE') AND m.retirado_en IS NULL
                          AND m.historico_sp_id IS NOT NULL AND m.completado_en IS NOT NULL
                          AND a.archivado_en IS NULL AND a.estado IN (:estados)
                          AND NOT EXISTS (SELECT 1 FROM anulacion n
                                          WHERE n.anticipo_sp_id = a.sp_id AND n.deshecho_en IS NULL
                                            AND n.anulado_en > NOW() - INTERVAL '5 minutes')
                        ORDER BY m.origen_sp_id
                        """)
                .param("estados", ESTADOS_MIGRABLES)
                .query(Long.class).list();
    }

    private void retirarLote(long lote, String actor, List<Long> ids) {
        long inicio = System.nanoTime();
        String estadoFinal = "TERMINADO";
        String mensaje = null;
        Map<String, Integer> resultados = new LinkedHashMap<>();
        try {
            Contexto ctx = new Contexto(lote, "LOTE-" + lote, props.graph().lists().anticipos(),
                    props.graph().lists().historico(), ZoneId.of("America/Los_Angeles"),
                    tiposReproducibles(props.graph().lists().anticipos()));
            total.set(ids.size());
            fase = "RETIRANDO";
            for (long id : ids) {
                if (cancelar.get()) {
                    estadoFinal = "DETENIDO";
                    break;
                }
                Resultado r = retirarUno(ctx, id);
                resultados.merge(r.resultado(), 1, Integer::sum);
                procesados.incrementAndGet();
                guardarContadores(lote, contadoresLote(resultados, 0, 0, inicio));
            }
        } catch (Exception e) {
            estadoFinal = "FALLIDO";
            mensaje = "El retiro se interrumpió: " + e.getMessage();
            log.warn("Lote de retiro {} interrumpido: {}", lote, e.getMessage());
        } finally {
            Map<String, Object> c = contadoresLote(resultados, 0, 0, inicio);
            cerrarLote(lote, estadoFinal, c, mensaje);
            log.info("Lote de retiro {} {}: {}", lote, estadoFinal, c);
            audit.ok(actor, "HISTORICO_LOTE_TERMINADO", "historico/lote/" + lote, Map.of("estado", estadoFinal));
            fase = null;
            enCurso.set(false);
        }
    }

    /**
     * Retira un elemento. Antes, contra SharePoint y no contra el espejo: la copia existe y es la
     * suya, el origen no cambio desde que se copio y cada adjunto del origen esta en el historico.
     * Si algo no cuadra no se retira y queda dicho por que. Nunca lanza.
     */
    private Resultado retirarUno(Contexto ctx, long id) {
        long inicio = System.nanoTime();
        Map<String, Object> detalle = new LinkedHashMap<>();
        List<String> problemas = new ArrayList<>();
        List<String> avisos = new ArrayList<>();
        try {
            record Copia(long historicoId, Instant origenModificado) {
            }
            Copia copia = jdbc.sql("""
                            SELECT historico_sp_id, EXTRACT(EPOCH FROM origen_modificado) AS modificado
                            FROM migracion_item WHERE origen_sp_id = :id
                            """)
                    .param("id", id)
                    .query((rs, n) -> new Copia(rs.getLong("historico_sp_id"),
                            rs.getObject("modificado") == null ? null
                                    : Instant.ofEpochMilli(Math.round(rs.getDouble("modificado") * 1000))))
                    .single();
            detalle.put("historicoId", copia.historicoId());

            JsonNode h = llamada(() -> listas.obtenerElemento(ctx.historico(), copia.historicoId())).path("fields");
            if (h.path("ID_Origen").asLong(-1) != id) {
                problemas.add("La copia del histórico no es de este anticipo (ID_Origen " + h.path("ID_Origen").asText("vacío") + ")");
                return registrar(ctx, id, "NO_RETIRADO", detalle, problemas, avisos, inicio, 0, 0);
            }

            JsonNode f = llamada(() -> listas.obtenerElemento(ctx.origen(), id)).path("fields");
            detalle.put("codigo", f.path("C_x00f3_digoAnticipo").asText(null));
            if (!ESTADOS_MIGRABLES.contains(f.path("Estado").asText(""))) {
                problemas.add("Su estado es «" + f.path("Estado").asText("") + "»: ya no es de los que se retiran");
                return registrar(ctx, id, "NO_RETIRADO", detalle, problemas, avisos, inicio, 0, 0);
            }
            Instant modificado = instanteDe(f.path("Modified"));
            Instant copiado = copia.origenModificado();
            if (modificado == null || copiado == null) {
                problemas.add("No se sabe cuándo se copió o se modificó por última vez");
                return registrar(ctx, id, "NO_RETIRADO", detalle, problemas, avisos, inicio, 0, 0);
            }
            if (modificado.isAfter(copiado.plusSeconds(1))) {
                // Tocado despues de copiarlo. Si ninguna version posterior cambio datos (el flujo diario),
                // la copia sigue valiendo; si alguna si, hay que ponerla al dia antes de retirar.
                List<String> cambios = cambiosDesde(ctx, id, copiado);
                if (!cambios.isEmpty()) {
                    jdbc.sql("UPDATE migracion_item SET estado = 'DESFASE', actualizado_en = NOW() WHERE origen_sp_id = :id")
                            .param("id", id).update();
                    avisos.add("Cambió en el origen después de copiarlo (" + String.join(", ", cambios)
                            + "): se pone al día con «Migrar todo lo pendiente»");
                    return registrar(ctx, id, "DESFASE", detalle, problemas, avisos, inicio, 0, 0);
                }
                avisos.add("Tocado en el origen después de copiarlo, sin cambios de datos");
            }

            List<SharePointRestClient.Adjunto> enOrigen = f.path("Attachments").asBoolean(false)
                    ? llamada(() -> rest.listarAdjuntosDe(ctx.origen(), id)) : List.of();
            if (!enOrigen.isEmpty()) {
                Set<String> enHistorico = new HashSet<>();
                llamada(() -> rest.listarAdjuntosDe(ctx.historico(), copia.historicoId()))
                        .forEach(a -> enHistorico.add(a.nombre()));
                List<String> faltan = enOrigen.stream().map(SharePointRestClient.Adjunto::nombre)
                        .filter(nombre -> !enHistorico.contains(nombre)).toList();
                if (!faltan.isEmpty()) {
                    problemas.add("Adjuntos que no están en el histórico: " + String.join(", ", faltan));
                    return registrar(ctx, id, "NO_RETIRADO", detalle, problemas, avisos, inicio, 0, 0);
                }
            }
            detalle.put("adjuntos", enOrigen.size());

            // Archivado antes de reciclar: la sincronizacion vera la baja y, al estar archivado, no
            // borrara el anticipo del espejo ni su expediente.
            jdbc.sql("UPDATE anticipo SET historico_sp_id = :h, archivado_en = NOW() WHERE sp_id = :id")
                    .param("h", copia.historicoId()).param("id", id).update();
            try {
                llamada(() -> {
                    rest.reciclar(ctx.origen(), id);
                    return null;
                });
            } catch (RuntimeException e) {
                jdbc.sql("UPDATE anticipo SET archivado_en = NULL WHERE sp_id = :id").param("id", id).update();
                throw e;
            }
            jdbc.sql("UPDATE migracion_item SET retirado_en = NOW(), actualizado_en = NOW() WHERE origen_sp_id = :id")
                    .param("id", id).update();

            // Los documentos pasan a leerse del historico (DocumentoService mira ahi si esta archivado).
            try {
                documentos.repasarCatalogo(id);
            } catch (Exception e) {
                avisos.add("Los documentos se reapuntarán al histórico la próxima vez que se abra: " + e.getMessage());
            }
            return registrar(ctx, id, "RETIRADO", detalle, problemas, avisos, inicio, 0, enOrigen.size());
        } catch (Exception e) {
            problemas.add(e.getMessage());
            return registrar(ctx, id, "ERROR", detalle, problemas, avisos, inicio, 0, 0);
        }
    }

    /** Columnas del origen que la migracion reproduce, y por tanto las que cuentan como «datos». */
    private Map<String, String> tiposReproducibles(String origen) {
        Map<String, String> tipos = new LinkedHashMap<>();
        for (SharePointListClient.ColumnaInfo c : listas.columnasDe(origen)) {
            if (!c.soloLectura() && !NO_REPRODUCIBLES.contains(c.nombreInterno()) && TIPOS_REPRODUCIBLES.contains(c.tipo())) {
                tipos.put(c.nombreInterno(), c.tipo());
            }
        }
        return tipos;
    }

    /**
     * Cuando se hizo la copia completa: el menor entre el Modified del origen que se copio y la fecha
     * en que se completo. Un reintento fallido puede haber pisado lo primero con un Modified posterior.
     */
    private Instant copiadoEn(long id) {
        return jdbc.sql("""
                        SELECT EXTRACT(EPOCH FROM LEAST(origen_modificado, completado_en)) FROM migracion_item
                        WHERE origen_sp_id = :id AND completado_en IS NOT NULL
                        """)
                .param("id", id)
                .query(Double.class).optional()
                .map(s -> Instant.ofEpochMilli(Math.round(s * 1000))).orElse(null);
    }

    /** Columnas que cambiaron en las versiones del origen posteriores a {@code desde}; vacia si ninguna. */
    private List<String> cambiosDesde(Contexto ctx, long id, Instant desde) {
        List<Version> versiones = leerVersiones(ctx, id);
        java.util.LinkedHashSet<String> cambios = new java.util.LinkedHashSet<>();
        for (int i = 1; i < versiones.size(); i++) {
            if (!versiones.get(i).modificado().isAfter(desde.plusSeconds(1))) {
                continue;
            }
            cambios.addAll(diferencias(ctx, versiones.get(i - 1), versiones.get(i), new ArrayList<>()).keySet());
        }
        cambios.remove("Modified");
        cambios.remove("Editor");
        return new ArrayList<>(cambios);
    }

    private Progreso iniciar(String tipo, String actor, java.util.function.LongConsumer trabajo) {
        if (!enCurso.compareAndSet(false, true)) {
            throw new ReglaNegocioException("Ya hay una operación de migración en curso");
        }
        try {
            cancelar.set(false);
            total.set(0);
            procesados.set(0);
            llamadas.set(0);
            long lote = crearLote(tipo, actor);
            loteActual = lote;
            tipoActual = tipo;
            fase = "PREPARANDO";
            inicioActual = Instant.now();
            audit.ok(actor, "HISTORICO_" + tipo + "_INICIADO", "historico/lote/" + lote, Map.of());
            ejecutor.execute(() -> trabajo.accept(lote));
        } catch (RuntimeException e) {
            enCurso.set(false);
            throw e;
        }
        return progreso();
    }

    /**
     * Elige el piloto a partir de la ultima simulacion completa: entre los antiguos, uno sin
     * adjuntos, el de mas adjuntos y el de mas versiones; entre los recientes, uno por cada valor de
     * «Tipo de operacion» que el historico no tenia como opcion, el de mas versiones y uno de
     * antiguedad media. Se completa hasta 10 con los mas antiguos y los mas recientes.
     */
    List<Long> seleccionarPiloto() {
        Long simulacion = jdbc.sql("SELECT max(id) FROM migracion_lote WHERE tipo = 'SIMULACION' AND estado = 'TERMINADO'")
                .query(Long.class).optional().orElse(null);
        if (simulacion == null) {
            throw new ReglaNegocioException("Antes del piloto hay que completar una simulación");
        }
        record Candidato(long id, int versiones, int adjuntos, String problemas) {
        }
        List<Candidato> pool = jdbc.sql("""
                        SELECT e.origen_sp_id, COALESCE((e.detalle->>'versiones')::int, 1) AS versiones,
                               COALESCE((e.detalle->>'adjuntos')::int, 0) AS adjuntos,
                               COALESCE(e.detalle->>'problemas', '') AS problemas
                        FROM migracion_evento e
                        WHERE e.lote_id = :sim AND e.resultado IN ('LISTO', 'CON_PROBLEMAS')
                          AND NOT EXISTS (SELECT 1 FROM migracion_item m
                                          WHERE m.origen_sp_id = e.origen_sp_id AND m.estado = 'COMPLETO')
                        ORDER BY e.origen_sp_id
                        """)
                .param("sim", simulacion)
                .query((rs, n) -> new Candidato(rs.getLong("origen_sp_id"), rs.getInt("versiones"),
                        rs.getInt("adjuntos"), rs.getString("problemas")))
                .list();
        if (pool.isEmpty()) {
            throw new ReglaNegocioException("No queda nada pendiente de migrar según la última simulación");
        }

        java.util.LinkedHashSet<Long> elegidos = new java.util.LinkedHashSet<>();
        List<Candidato> antiguos = pool.subList(0, Math.min(150, pool.size()));
        antiguos.stream().filter(c -> c.adjuntos() == 0).findFirst().ifPresent(c -> elegidos.add(c.id()));
        antiguos.stream().max(Comparator.comparingInt(Candidato::adjuntos)).ifPresent(c -> elegidos.add(c.id()));
        antiguos.stream().max(Comparator.comparingInt(Candidato::versiones)).ifPresent(c -> elegidos.add(c.id()));
        for (Candidato c : antiguos) {
            if (elegidos.size() >= 5) {
                break;
            }
            elegidos.add(c.id());
        }

        List<Candidato> recientes = pool.subList(pool.size() / 2, pool.size());
        for (String valor : VALORES_A_PROBAR) {
            String marca = "«" + valor + "»";
            recientes.stream().filter(c -> c.problemas().contains(marca)).findFirst()
                    .or(() -> pool.stream().filter(c -> c.problemas().contains(marca)).findFirst())
                    .ifPresent(c -> elegidos.add(c.id()));
        }
        recientes.stream().filter(c -> !elegidos.contains(c.id()))
                .max(Comparator.comparingInt(Candidato::versiones)).ifPresent(c -> elegidos.add(c.id()));
        if (elegidos.size() < TAMANO_PILOTO) {
            elegidos.add(pool.get(pool.size() * 3 / 4).id());
        }
        for (int i = pool.size() - 1; i >= 0 && elegidos.size() < TAMANO_PILOTO; i--) {
            elegidos.add(pool.get(i).id());
        }
        List<Long> lista = new ArrayList<>(elegidos);
        return new ArrayList<>(lista.subList(0, Math.min(TAMANO_PILOTO, lista.size())));
    }

    private void ejecutarLote(long lote, String actor, List<Long> ids) {
        long inicio = System.nanoTime();
        String estadoFinal = "TERMINADO";
        String mensaje = null;
        Map<String, Integer> resultados = new LinkedHashMap<>();
        long versionesCopiadas = 0;
        long adjuntosCopiados = 0;
        try {
            Contexto ctx = preparar(lote);
            total.set(ids.size());
            fase = "MIGRANDO";
            int seguidos = 0;
            for (long id : ids) {
                if (cancelar.get()) {
                    estadoFinal = "DETENIDO";
                    break;
                }
                Resultado r = migrarUno(ctx, id);
                for (int intento = 0; r.transitorio() && intento < ESPERAS_REINTENTO.size() && !cancelar.get(); intento++) {
                    Duration espera = ESPERAS_REINTENTO.get(intento);
                    log.info("Anticipo {}: fallo de conexion, se reintenta en {} s", id, espera.toSeconds());
                    fase = "ESPERANDO_CONEXION";
                    if (!dormir(espera)) {
                        break;
                    }
                    fase = "MIGRANDO";
                    r = migrarUno(ctx, id);
                }
                if (r.transitorio()) {
                    seguidos++;
                    if (seguidos >= FALLOS_SEGUIDOS_MAX) {
                        estadoFinal = "DETENIDO";
                        mensaje = "Se detuvo tras " + seguidos + " anticipos seguidos sin poder hablar con Microsoft; "
                                + "el resto queda pendiente. Revise la conexión y vuelva a lanzarlo.";
                        log.warn("Lote de migracion {} detenido: {}", lote, mensaje);
                        resultados.merge(r.resultado(), 1, Integer::sum);
                        procesados.incrementAndGet();
                        break;
                    }
                } else {
                    seguidos = 0;
                }
                resultados.merge(r.resultado(), 1, Integer::sum);
                versionesCopiadas += r.versionesCopiadas();
                adjuntosCopiados += r.adjuntosCopiados();
                procesados.incrementAndGet();
                guardarContadores(lote, contadoresLote(resultados, versionesCopiadas, adjuntosCopiados, inicio));
            }
        } catch (Exception e) {
            estadoFinal = "FALLIDO";
            mensaje = "El lote se interrumpió: " + e.getMessage();
            log.warn("Lote de migracion {} interrumpido: {}", lote, e.getMessage());
        } finally {
            Map<String, Object> c = contadoresLote(resultados, versionesCopiadas, adjuntosCopiados, inicio);
            cerrarLote(lote, estadoFinal, c, mensaje);
            log.info("Lote de migracion {} {}: {}", lote, estadoFinal, c);
            audit.ok(actor, "HISTORICO_LOTE_TERMINADO", "historico/lote/" + lote, Map.of("estado", estadoFinal));
            fase = null;
            enCurso.set(false);
        }
    }

    /**
     * Deja lista la lista historica y comprueba que el sitio sigue en el idioma y la zona con los
     * que se probaron las fechas. Si alguien los cambia, las fechas saldrian desplazadas en silencio.
     */
    private Contexto preparar(long lote) {
        PreparacionHistorico.Resultado columnas = preparacion.asegurarColumnas();
        if (!columnas.errores().isEmpty()) {
            throw new IllegalStateException("No se pudieron crear columnas en el histórico: " + columnas.errores());
        }
        preparacion.asegurarLimiteVersiones();
        preparacion.asegurarElecciones();
        preparacionCache = null;

        JsonNode regional = rest.configuracionRegional();
        int idioma = regional.path("LocaleId").asInt();
        int zona = regional.path("TimeZone").path("Id").asInt();
        if (idioma != 1033 || zona != 13) {
            throw new IllegalStateException("La configuración regional del sitio cambió (idioma " + idioma + ", zona "
                    + zona + "); hay que revisar el formato de fechas antes de migrar");
        }

        String origen = props.graph().lists().anticipos();
        Map<String, String> tipos = new LinkedHashMap<>();
        for (SharePointListClient.ColumnaInfo c : listas.columnasDe(origen)) {
            if (!c.soloLectura() && !NO_REPRODUCIBLES.contains(c.nombreInterno()) && TIPOS_REPRODUCIBLES.contains(c.tipo())) {
                tipos.put(c.nombreInterno(), c.tipo());
            }
        }
        return new Contexto(lote, "LOTE-" + lote, origen, props.graph().lists().historico(),
                ZoneId.of("America/Los_Angeles"), tipos);
    }

    /**
     * Migra un anticipo (spec 7.1): relee el origen, crea o retoma el elemento del historico,
     * reproduce las versiones con su fecha y su autor, copia y verifica los adjuntos y cierra con los
     * datos de la ultima version. Nunca lanza: todo fallo queda en el control y en el reporte.
     */
    private Resultado migrarUno(Contexto ctx, long id) {
        long inicio = System.nanoTime();
        Map<String, Object> detalle = new LinkedHashMap<>();
        List<String> problemas = new ArrayList<>();
        List<String> avisos = new ArrayList<>();
        Long destino = null;
        int n = 0;
        int adjOrigen = 0;
        int adjCopiados = 0;
        try {
            // Antes de hablar con Microsoft: si la red se cae en la primera lectura, el anticipo
            // tiene que quedar registrado igual, o «Reintentar fallidos» no lo vera nunca
            // (lote 5 del 20/09: 2 322 fallos sin rastro por este motivo).
            iniciarControl(id, ctx.lote(), null);
            JsonNode f = llamada(() -> listas.obtenerElemento(ctx.origen(), id)).path("fields");
            detalle.put("codigo", f.path("C_x00f3_digoAnticipo").asText(null));
            if (!ESTADOS_MIGRABLES.contains(f.path("Estado").asText(""))) {
                avisos.add("Su estado ya no es de los que se migran sino «" + f.path("Estado").asText("") + "»");
                guardarControl(id, "OMITIDO", null, null, null, null, null, problemas, avisos, null, null, false);
                return registrar(ctx, id, "OMITIDO", detalle, problemas, avisos, inicio, 0, 0);
            }
            Control control = leerControl(id);
            if (control != null && "COMPLETO".equals(control.estado())) {
                detalle.put("historicoId", control.historicoId());
                avisos.add("Ya estaba migrado: no se copia dos veces");
                return registrar(ctx, id, "YA_MIGRADO", detalle, problemas, avisos, inicio, 0, 0);
            }
            // Ya se copio entera alguna vez y el origen tiene versiones posteriores. Un flujo diario de
            // Power Automate las crea sin cambiar ningun dato (28/09/2026: 262 de 266). Solo se rehace
            // la copia si alguna cambio algo; si no, esta al dia y no se escribe nada.
            boolean puestaAlDia = false;
            Instant copiadoEn = control == null || control.historicoId() == null ? null : copiadoEn(id);
            if (copiadoEn != null) {
                List<String> cambios = cambiosDesde(ctx, id, copiadoEn);
                if (cambios.isEmpty()) {
                    jdbc.sql("""
                                    UPDATE migracion_item
                                    SET estado = 'COMPLETO', origen_modificado = CAST(:mod AS timestamptz),
                                        ultimo_error = NULL, actualizado_en = NOW()
                                    WHERE origen_sp_id = :id
                                    """)
                            .param("mod", f.path("Modified").asText(null), java.sql.Types.VARCHAR).param("id", id).update();
                    detalle.put("historicoId", control.historicoId());
                    avisos.add("Después de copiarlo solo tuvo versiones sin cambios de datos: la copia está al día");
                    return registrar(ctx, id, "AL_DIA", detalle, problemas, avisos, inicio, 0, 0);
                }
                puestaAlDia = true;
                detalle.put("cambiosTrasCopia", cambios);
            }
            anotarCodigo(id, f.path("C_x00f3_digoAnticipo").asText(null));
            destino = control == null ? null : control.historicoId();
            if (destino == null) {
                List<Long> existentes = llamada(() -> listas.buscarPorNumero(ctx.historico(), "ID_Origen", id));
                if (!existentes.isEmpty()) {
                    destino = existentes.get(0);
                    avisos.add("Se retomó la copia que ya existía en el histórico");
                }
            }

            List<Version> versiones = leerVersiones(ctx, id);
            n = versiones.size();
            if (n == 0) {
                throw new IllegalStateException("No se pudo leer su historial de versiones");
            }
            List<SharePointRestClient.Adjunto> adjuntosOrigen = f.path("Attachments").asBoolean(false)
                    ? llamada(() -> rest.listarAdjuntosDe(ctx.origen(), id))
                    : List.of();
            adjOrigen = adjuntosOrigen.size();
            boolean conAdjuntos = adjOrigen > 0;
            int reproducibles = conAdjuntos && n >= 2 ? n - 1 : n;
            detalle.put("versiones", n);
            detalle.put("adjuntos", adjOrigen);

            // 1. Crear el elemento y dejar la version 1 con sus datos, su fecha y su autor.
            if (destino == null) {
                destino = crearEnHistorico(ctx, id, f);
                guardarControl(id, "ITEM_CREADO", destino, n, 0, adjOrigen, 0, problemas, avisos, null, null, false);
                Version v1 = versiones.get(0);
                Map<String, String> valores = valoresCompletos(ctx, v1, problemas);
                Instant creado = instanteDe(f.path("Created"));
                if (creado != null) {
                    valores.put("Created", ctx.fecha(creado));
                }
                valores.put("Modified", ctx.fecha(v1.modificado()));
                ponerPersona(valores, "Author", v1.autor(), avisos, "el autor del elemento");
                ponerPersona(valores, "Editor", v1.editor(), avisos, "el autor de la versión " + v1.etiqueta());
                aplicar(ctx, destino, valores, true, v1.etiqueta(), problemas);
            }
            final long dest = destino;
            detalle.put("historicoId", dest);

            // 2. Reproducir las versiones siguientes, retomando por la que toque.
            List<SharePointRestClient.Adjunto> adjuntosDestino = llamada(() -> rest.listarAdjuntosDe(ctx.historico(), dest));
            if (adjuntosDestino.isEmpty()) {
                int yaCopiadas = llamada(() -> rest.contarVersiones(ctx.historico(), dest));
                for (int k = Math.max(yaCopiadas, 1) + 1; k <= reproducibles; k++) {
                    Version actual = versiones.get(k - 1);
                    Map<String, String> valores = diferencias(ctx, versiones.get(k - 2), actual, problemas);
                    valores.put("Modified", ctx.fecha(actual.modificado()));
                    ponerPersona(valores, "Editor", actual.editor(), avisos, "el autor de la versión " + actual.etiqueta());
                    aplicar(ctx, dest, valores, false, actual.etiqueta(), problemas);
                    if (k % 25 == 0) {
                        guardarControl(id, "ITEM_CREADO", dest, n, k, adjOrigen, 0, problemas, avisos, null, null, false);
                    }
                }
            }
            guardarControl(id, "VERSIONES_OK", dest, n, reproducibles, adjOrigen, 0, problemas, avisos, null, null, false);

            // 3. Adjuntos: copiar, verificar y absorber las versiones que crean.
            if (conAdjuntos) {
                java.util.Set<String> yaEstan = new HashSet<>();
                adjuntosDestino.forEach(a -> yaEstan.add(a.nombre()));
                int subidos = 0;
                for (SharePointRestClient.Adjunto a : adjuntosOrigen) {
                    if (yaEstan.contains(a.nombre())) {
                        continue;
                    }
                    try {
                        byte[] contenido = llamada(() -> rest.descargarAdjunto(a.rutaServidor()));
                        llamada(() -> rest.adjuntarEn(ctx.historico(), dest, a.nombre(), contenido));
                        subidos++;
                    } catch (Exception e) {
                        problemas.add("Adjunto «" + a.nombre() + "» no copiado: " + e.getMessage());
                    }
                }
                adjCopiados = verificarAdjuntos(ctx, dest, adjuntosOrigen, problemas);

                Version ultima = versiones.get(n - 1);
                if (subidos > 0 || !ultimaVersionCoincide(ctx, dest, ultima)) {
                    Map<String, String> valores = n >= 2
                            ? diferencias(ctx, versiones.get(n - 2), ultima, problemas)
                            : new LinkedHashMap<>();
                    valores.put("Modified", ctx.fecha(ultima.modificado()));
                    ponerPersona(valores, "Editor", ultima.editor(), avisos, "el autor de la versión " + ultima.etiqueta());
                    aplicar(ctx, dest, valores, true, ultima.etiqueta(), problemas);
                }
                if (n == 1) {
                    avisos.add("Tiene una sola versión y adjuntos: en el histórico quedan dos versiones iguales");
                }
            }

            // 4. Verificacion final.
            int finales = llamada(() -> rest.contarVersiones(ctx.historico(), dest));
            int maximo = n + (conAdjuntos ? adjOrigen : 0);
            detalle.put("versionesCopiadas", finales);
            detalle.put("adjuntosCopiados", adjCopiados);
            boolean versionesOk = finales >= n && finales <= maximo;
            if (!versionesOk && puestaAlDia && finales < n
                    && ultimaVersionCoincide(ctx, dest, versiones.get(n - 1))) {
                // Faltan versiones en el historico, pero son las vacias del flujo diario: el contenido
                // de la ultima coincide con el origen, que es lo que importa.
                versionesOk = true;
                avisos.add("El origen tiene " + n + " versiones y el histórico " + finales + ": las que faltan no "
                        + "cambiaron ningún dato; la última versión coincide con el origen");
            }
            if (!versionesOk) {
                problemas.add("El histórico tiene " + finales + " versiones y el origen " + n
                        + " (se admitían hasta " + maximo + " contando las que crean los adjuntos)");
            } else if (finales > n) {
                avisos.add("Quedan " + (finales - n) + " versiones técnicas de subir los adjuntos: la política de "
                        + "retención del sitio no permite retirarlas (el contenido de la última versión sí es el "
                        + "del origen)");
            }
            boolean adjuntosOk = adjCopiados == adjOrigen;
            boolean completo = versionesOk && adjuntosOk;
            guardarControl(id, completo ? "COMPLETO" : "INCOMPLETO", dest, n, finales, adjOrigen, adjCopiados,
                    problemas, avisos, null, f.path("Modified").asText(null), completo);
            String resultado = !completo ? "ERROR" : problemas.isEmpty() ? "MIGRADO" : "MIGRADO_CON_INCIDENCIAS";
            return registrar(ctx, id, resultado, detalle, problemas, avisos, inicio, finales, adjCopiados);
        } catch (Exception e) {
            problemas.add("Falló: " + e.getMessage());
            log.warn("Migracion del anticipo {} fallida: {}", id, e.getMessage());
            try {
                guardarControl(id, "ERROR", destino, n == 0 ? null : n, null, adjOrigen, adjCopiados, problemas, avisos,
                        e.getMessage(), null, false);
            } catch (Exception ignorada) {
                log.warn("No se pudo registrar el fallo del anticipo {} en el control: {}", id, ignorada.getMessage());
            }
            if (destino != null) {
                detalle.put("historicoId", destino);
            }
            boolean transitorio = esFalloDeConexion(e);
            detalle.put("transitorio", transitorio);
            registrar(ctx, id, "ERROR", detalle, problemas, avisos, inicio, 0, adjCopiados);
            return new Resultado("ERROR", 0, adjCopiados, transitorio);
        }
    }

    private long crearEnHistorico(Contexto ctx, long id, JsonNode f) {
        Map<String, Object> campos = new LinkedHashMap<>();
        campos.put("Title", f.path("Title").asText(""));
        campos.put("ID_Origen", id);
        ponerSiHay(campos, "Creado_Origen", f.path("Created").asText(null));
        ponerSiHay(campos, "Modificado_Origen", f.path("Modified").asText(null));
        ponerSiHay(campos, "Creado_por_OrigenLookupId", f.path("AuthorLookupId").asText(null));
        ponerSiHay(campos, "Modificado_por_OrigenLookupId", f.path("EditorLookupId").asText(null));
        campos.put("Migrado_en", Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS).toString());
        campos.put("Lote_Migracion", ctx.etiquetaLote());
        return llamada(() -> listas.crearElemento(ctx.historico(), campos));
    }

    private List<Version> leerVersiones(Contexto ctx, long id) {
        JsonNode lista = llamada(() -> rest.versiones(ctx.origen(), id)).path("value");
        List<Version> versiones = new ArrayList<>();
        for (JsonNode v : lista) {
            Map<String, JsonNode> valores = new LinkedHashMap<>();
            v.fieldNames().forEachRemaining(clave -> {
                String nombre = nombreInterno(clave);
                if (ctx.tipos().containsKey(nombre)) {
                    valores.put(nombre, v.get(clave));
                }
            });
            versiones.add(new Version(v.path("VersionLabel").asText(), valores, instanteDe(v.path("Modified")),
                    v.path("Editor"), v.path("Author")));
        }
        versiones.sort(Comparator.comparingDouble(v -> etiquetaNumerica(v.etiqueta())));
        return versiones;
    }

    /**
     * Aplica una version con ValidateUpdateListItem. Un campo rechazado anula toda la llamada (banco
     * del 18/09), asi que se repite sin los rechazados y se anotan como «campos no migrados».
     */
    private void aplicar(Contexto ctx, long dest, Map<String, String> valores, boolean sinVersionNueva, String etiqueta,
                         List<String> problemas) {
        Map<String, String> pendientes = new LinkedHashMap<>(valores);
        for (int intento = 0; intento < 4; intento++) {
            List<SharePointRestClient.ResultadoCampo> resultado =
                    llamada(() -> rest.validarYActualizar(ctx.historico(), dest, pendientes, sinVersionNueva));
            List<SharePointRestClient.ResultadoCampo> rechazados =
                    resultado.stream().filter(SharePointRestClient.ResultadoCampo::error).toList();
            if (rechazados.isEmpty()) {
                return;
            }
            for (SharePointRestClient.ResultadoCampo r : rechazados) {
                problemas.add("Versión " + etiqueta + ": no se migró " + r.campo() + " (" + r.mensaje() + ")");
                pendientes.remove(r.campo());
            }
            if (pendientes.isEmpty()) {
                return;
            }
        }
        throw new IllegalStateException("La versión " + etiqueta + " no se pudo aplicar");
    }

    private Map<String, String> valoresCompletos(Contexto ctx, Version v, List<String> problemas) {
        Map<String, String> valores = new LinkedHashMap<>();
        for (Map.Entry<String, String> col : ctx.tipos().entrySet()) {
            JsonNode valor = v.valores().get(col.getKey());
            if (vacio(valor)) {
                continue;
            }
            poner(ctx, valores, col.getKey(), col.getValue(), valor, v.etiqueta(), problemas);
        }
        return valores;
    }

    /** Solo los campos que cambian entre dos versiones: menos datos y menos ocasiones de rechazo. */
    private Map<String, String> diferencias(Contexto ctx, Version previa, Version actual, List<String> problemas) {
        Map<String, String> valores = new LinkedHashMap<>();
        for (Map.Entry<String, String> col : ctx.tipos().entrySet()) {
            JsonNode antes = previa.valores().get(col.getKey());
            JsonNode ahora = actual.valores().get(col.getKey());
            if (igual(antes, ahora)) {
                continue;
            }
            if (vacio(ahora)) {
                valores.put(col.getKey(), "");
            } else {
                poner(ctx, valores, col.getKey(), col.getValue(), ahora, actual.etiqueta(), problemas);
            }
        }
        return valores;
    }

    private void poner(Contexto ctx, Map<String, String> valores, String campo, String tipo, JsonNode valor,
                       String etiqueta, List<String> problemas) {
        String texto = formatear(ctx, tipo, valor);
        if (texto == null) {
            problemas.add("Versión " + etiqueta + ": no se migró " + campo
                    + " (el sitio ya no sabe quién es esa persona)");
        } else {
            valores.put(campo, texto);
        }
    }

    /** Valor en el formato de texto que espera ValidateUpdateListItem en este sitio. */
    private String formatear(Contexto ctx, String tipo, JsonNode v) {
        switch (tipo) {
            case "number", "currency" -> {
                return v.isNumber() ? v.decimalValue().stripTrailingZeros().toPlainString() : v.asText();
            }
            case "boolean" -> {
                boolean si = v.isBoolean() ? v.asBoolean() : "true".equalsIgnoreCase(v.asText()) || "1".equals(v.asText());
                return si ? "1" : "0";
            }
            case "dateTime" -> {
                Instant i = instanteDe(v);
                return i == null ? "" : ctx.fecha(i);
            }
            case "personOrGroup" -> {
                return clavesDePersonas(v);
            }
            default -> {
                return v.asText();
            }
        }
    }

    private void ponerPersona(Map<String, String> valores, String campo, JsonNode persona, List<String> avisos,
                              String descripcion) {
        String claves = vacio(persona) ? null : clavesDePersonas(persona);
        if (claves == null || claves.isEmpty()) {
            avisos.add("No se pudo fijar " + descripcion + ": el sitio ya no sabe quién es esa persona");
        } else {
            valores.put(campo, claves);
        }
    }

    /**
     * Personas como las espera ValidateUpdateListItem.
     *
     * <p>Se manda la entidad completa del selector de personas con {@code IsResolved}, no solo el
     * correo: asi SharePoint acepta el valor sin volver a buscar a la persona. Es lo unico que
     * funciona con quien ya causo baja —el piloto del 19/09 perdio 8 de 10 anticipos por eso—, y
     * el claim se obtiene del identificador de la persona en el sitio, que no caduca.
     *
     * @return el valor a escribir, cadena vacia si el campo iba vacio, o nulo si no se pudo
     *         averiguar quien es
     */
    private String clavesDePersonas(JsonNode v) {
        List<JsonNode> personas = new ArrayList<>();
        if (v.isArray()) {
            v.forEach(personas::add);
        } else {
            personas.add(v);
        }
        List<String> claves = new ArrayList<>();
        for (JsonNode p : personas) {
            if (personaVacia(p)) {
                continue;
            }
            long idEnSitio = p.path("LookupId").asLong(0);
            String correo = p.path("Email").asText("");
            String login = idEnSitio > 0 ? llamada(() -> rest.loginDeUsuario(idEnSitio)) : null;
            if (login == null && !correo.isBlank()) {
                login = "i:0#.f|membership|" + correo;
            }
            if (login == null) {
                return null;
            }
            claves.add("{'Key':'" + login + "','IsResolved':true,'EntityType':'User'"
                    + ",'DisplayText':'" + p.path("LookupValue").asText("").replace("'", " ") + "'}");
        }
        return claves.isEmpty() ? "" : "[" + String.join(",", claves) + "]";
    }

    /**
     * Persona «nadie». SharePoint no omite el campo cuando esta vacio: lo devuelve con
     * {@code LookupId: -1}, que confundido con una persona real daba «persona sin correo».
     */
    private static boolean personaVacia(JsonNode p) {
        return p == null || !p.isObject() || p.path("LookupId").asLong(0) <= 0;
    }

    private int verificarAdjuntos(Contexto ctx, long dest, List<SharePointRestClient.Adjunto> origen,
                                  List<String> problemas) {
        Map<String, SharePointRestClient.Adjunto> enDestino = new LinkedHashMap<>();
        llamada(() -> rest.listarAdjuntosDe(ctx.historico(), dest)).forEach(a -> enDestino.put(a.nombre(), a));
        int verificados = 0;
        for (SharePointRestClient.Adjunto a : origen) {
            SharePointRestClient.Adjunto d = enDestino.get(a.nombre());
            if (d == null) {
                problemas.add("Adjunto «" + a.nombre() + "»: no está en el histórico");
                continue;
            }
            long tamOrigen = llamada(() -> rest.tamanoArchivo(a.rutaServidor()));
            long tamDestino = llamada(() -> rest.tamanoArchivo(d.rutaServidor()));
            if (tamOrigen != tamDestino) {
                problemas.add("Adjunto «" + a.nombre() + "»: tamaño distinto (" + tamOrigen + " / " + tamDestino + " bytes)");
            } else {
                verificados++;
            }
        }
        return verificados;
    }

    /** Si la version mas reciente del historico ya tiene la fecha y el autor de la ultima del origen. */
    private boolean ultimaVersionCoincide(Contexto ctx, long dest, Version ultima) {
        JsonNode reciente = llamada(() -> rest.versiones(ctx.historico(), dest)).path("value").path(0);
        Instant enDestino = instanteDe(reciente.path("Modified"));
        return enDestino != null && ultima.modificado() != null
                && enDestino.truncatedTo(java.time.temporal.ChronoUnit.MINUTES)
                        .equals(ultima.modificado().truncatedTo(java.time.temporal.ChronoUnit.MINUTES));
    }

    private Resultado registrar(Contexto ctx, long id, String resultado, Map<String, Object> detalle,
                                List<String> problemas, List<String> avisos, long inicio, int versiones, int adjuntos) {
        detalle.put("problemas", problemas);
        detalle.put("avisos", avisos);
        detalle.put("duracionMs", ms(inicio));
        registrarEvento(ctx.lote(), id, resultado, detalle);
        return new Resultado(resultado, versiones, adjuntos);
    }

    private Map<String, Object> contadoresLote(Map<String, Integer> resultados, long versiones, long adjuntos,
                                               long inicioNanos) {
        Map<String, Object> c = new LinkedHashMap<>(resultados);
        long msTotal = ms(inicioNanos);
        long n = llamadas.get();
        c.put("revisados", procesados.get());
        c.put("versionesCopiadas", versiones);
        c.put("adjuntosCopiados", adjuntos);
        c.put("segundos", msTotal / 1000);
        c.put("llamadas", n);
        if (n > 0 && procesados.get() > 0) {
            double msPorLlamada = (double) msTotal / n;
            c.put("msPorLlamada", Math.round(msPorLlamada));
            c.put("segundosPorAnticipo", Math.round(msTotal / 1000.0 / procesados.get()));
            JsonNode sim = contadoresUltimaSimulacion();
            if (sim != null) {
                long llamadasTotal = sim.path("pendientes").asLong() * LLAMADAS_FIJAS + sim.path("versionesTotal").asLong()
                        + LLAMADAS_POR_ADJUNTO_MIGRACION * sim.path("adjuntosTotal").asLong();
                c.put("horasEstimadasTotal", Math.round(llamadasTotal * msPorLlamada / 360_000.0) / 10.0);
            }
        }
        return c;
    }

    private JsonNode contadoresUltimaSimulacion() {
        return jdbc.sql("""
                        SELECT contadores::text FROM migracion_lote
                        WHERE tipo = 'SIMULACION' AND estado = 'TERMINADO' ORDER BY id DESC LIMIT 1
                        """)
                .query(String.class).optional().map(this::leerJson).orElse(null);
    }

    private <T> T llamada(java.util.function.Supplier<T> accion) {
        llamadas.incrementAndGet();
        return accion.get();
    }

    private Control leerControl(long id) {
        return jdbc.sql("SELECT estado, historico_sp_id FROM migracion_item WHERE origen_sp_id = :id")
                .param("id", id)
                .query((rs, n) -> new Control(rs.getString("estado"), rs.getObject("historico_sp_id", Long.class)))
                .optional()
                .orElse(null);
    }

    private void iniciarControl(long id, long lote, String codigo) {
        jdbc.sql("""
                        INSERT INTO migracion_item (origen_sp_id, estado, codigo_anticipo, ultimo_lote_id, intentos)
                        VALUES (:id, 'PENDIENTE', :codigo, :lote, 1)
                        ON CONFLICT (origen_sp_id) DO UPDATE SET
                            intentos = migracion_item.intentos + 1,
                            ultimo_lote_id = EXCLUDED.ultimo_lote_id,
                            codigo_anticipo = COALESCE(EXCLUDED.codigo_anticipo, migracion_item.codigo_anticipo),
                            actualizado_en = NOW()
                        """)
                .param("id", id)
                .param("codigo", codigo, java.sql.Types.VARCHAR)
                .param("lote", lote)
                .update();
    }

    /** Solo el codigo: no cuenta como intento nuevo. */
    private void anotarCodigo(long id, String codigo) {
        if (codigo == null || codigo.isBlank()) {
            return;
        }
        jdbc.sql("UPDATE migracion_item SET codigo_anticipo = :codigo, actualizado_en = NOW() WHERE origen_sp_id = :id")
                .param("codigo", codigo)
                .param("id", id)
                .update();
    }

    /**
     * Si el fallo es de red o de renovacion de credenciales, no es culpa del anticipo: reintentarlo
     * mas tarde tiene sentido y el lote no deberia darlo por perdido.
     */
    private static boolean esFalloDeConexion(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            String m = t.getMessage();
            if (m != null && (m.contains("Fallo de red hablando con Microsoft")
                    || m.contains("Fallo la renovacion del token"))) {
                return true;
            }
            if (t instanceof java.io.IOException || t instanceof java.net.UnknownHostException) {
                return true;
            }
        }
        return false;
    }

    private void guardarControl(long id, String estado, Long historicoId, Integer versionesOrigen,
                                Integer versionesCopiadas, Integer adjuntosOrigen, Integer adjuntosCopiados,
                                List<String> problemas, List<String> avisos, String error, String origenModificado,
                                boolean completo) {
        jdbc.sql("""
                        UPDATE migracion_item SET
                            estado = :estado,
                            historico_sp_id = COALESCE(:historico, historico_sp_id),
                            versiones_origen = COALESCE(:vOrigen, versiones_origen),
                            versiones_copiadas = COALESCE(:vCopiadas, versiones_copiadas),
                            adjuntos_origen = COALESCE(:aOrigen, adjuntos_origen),
                            adjuntos_copiados = COALESCE(:aCopiados, adjuntos_copiados),
                            campos_no_migrados = CAST(:problemas AS jsonb),
                            incidencias = CAST(:avisos AS jsonb),
                            ultimo_error = :error,
                            origen_modificado = COALESCE(CAST(:origenModificado AS timestamptz), origen_modificado),
                            completado_en = CASE WHEN :completo THEN NOW() ELSE completado_en END,
                            actualizado_en = NOW()
                        WHERE origen_sp_id = :id
                        """)
                .param("estado", estado)
                .param("historico", historicoId, java.sql.Types.BIGINT)
                .param("vOrigen", versionesOrigen, java.sql.Types.INTEGER)
                .param("vCopiadas", versionesCopiadas, java.sql.Types.INTEGER)
                .param("aOrigen", adjuntosOrigen, java.sql.Types.INTEGER)
                .param("aCopiados", adjuntosCopiados, java.sql.Types.INTEGER)
                .param("problemas", escribirJson(problemas))
                .param("avisos", escribirJson(avisos))
                .param("error", error, java.sql.Types.VARCHAR)
                .param("origenModificado", origenModificado, java.sql.Types.VARCHAR)
                .param("completo", completo)
                .param("id", id)
                .update();
    }

    /** Las claves de las versiones llegan escapadas: {@code Email_x005f_agencia} → {@code Email_agencia}. */
    static String nombreInterno(String claveVersion) {
        String n = claveVersion.startsWith("OData_") ? claveVersion.substring("OData_".length()) : claveVersion;
        return n.replace("_x005f_", "_");
    }

    private static boolean vacio(JsonNode v) {
        return v == null || v.isMissingNode() || v.isNull()
                || (v.isTextual() && v.asText().isBlank())
                || (v.isArray() && v.isEmpty())
                // Persona o busqueda sin valor: SharePoint la devuelve como LookupId -1.
                || (v.isObject() && v.has("LookupId") && v.path("LookupId").asLong(0) <= 0);
    }

    private static boolean igual(JsonNode a, JsonNode b) {
        if (vacio(a) || vacio(b)) {
            return vacio(a) && vacio(b);
        }
        if (a.isNumber() && b.isNumber()) {
            return a.decimalValue().compareTo(b.decimalValue()) == 0;
        }
        if (a.isContainerNode() || b.isContainerNode()) {
            return idsDePersonas(a).equals(idsDePersonas(b));
        }
        return a.asText().equals(b.asText());
    }

    private static List<String> idsDePersonas(JsonNode v) {
        List<String> ids = new ArrayList<>();
        if (v.isArray()) {
            v.forEach(p -> ids.add(p.path("LookupId").asText(p.toString())));
        } else {
            ids.add(v.path("LookupId").asText(v.toString()));
        }
        return ids;
    }

    private static Instant instanteDe(JsonNode v) {
        if (v == null || v.isNull() || v.isMissingNode() || v.asText().isBlank()) {
            return null;
        }
        String texto = v.asText();
        try {
            return Instant.parse(texto);
        } catch (Exception e) {
            return java.time.LocalDateTime.parse(texto).toInstant(java.time.ZoneOffset.UTC);
        }
    }

    private static double etiquetaNumerica(String etiqueta) {
        try {
            return Double.parseDouble(etiqueta);
        } catch (Exception e) {
            return 0;
        }
    }

    private static void ponerSiHay(Map<String, Object> campos, String nombre, String valor) {
        if (valor != null && !valor.isBlank()) {
            campos.put(nombre, valor);
        }
    }

    // ---------------------------------------------------------------------------------
    // Lotes y eventos
    // ---------------------------------------------------------------------------------

    /** Un lote que quedo EN_CURSO al apagarse el servidor ya no avanza: se marca como fallido. */
    @PostConstruct
    void marcarInterrumpidos() {
        int n = jdbc.sql("""
                        UPDATE migracion_lote SET estado = 'FALLIDO', fin = NOW(),
                            mensaje = 'Interrumpido por un reinicio del servidor'
                        WHERE estado = 'EN_CURSO'
                        """)
                .update();
        if (n > 0) {
            log.warn("{} lote(s) de migracion quedaron a medias por un reinicio y se marcan como fallidos", n);
        }
    }

    private long crearLote(String tipo, String actor) {
        return jdbc.sql("INSERT INTO migracion_lote (tipo, iniciado_por) VALUES (:tipo, :actor) RETURNING id")
                .param("tipo", tipo)
                .param("actor", actor)
                .query(Long.class)
                .single();
    }

    private void registrarEvento(long lote, long origen, String resultado, Map<String, Object> detalle) {
        jdbc.sql("""
                        INSERT INTO migracion_evento (lote_id, origen_sp_id, resultado, detalle)
                        VALUES (:lote, :origen, :resultado, CAST(:detalle AS jsonb))
                        """)
                .param("lote", lote)
                .param("origen", origen)
                .param("resultado", resultado)
                .param("detalle", escribirJson(detalle))
                .update();
    }

    /** Espera salvo que pidan detener; devuelve false si hay que dejarlo. */
    private boolean dormir(Duration espera) {
        long fin = System.nanoTime() + espera.toNanos();
        while (System.nanoTime() < fin) {
            if (cancelar.get()) {
                return false;
            }
            try {
                Thread.sleep(1000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return true;
    }

    private void guardarContadores(long lote, Map<String, Object> contadores) {
        jdbc.sql("UPDATE migracion_lote SET contadores = CAST(:c AS jsonb) WHERE id = :id")
                .param("c", escribirJson(contadores))
                .param("id", lote)
                .update();
    }

    private void cerrarLote(long lote, String estado, Map<String, Object> contadores, String mensaje) {
        jdbc.sql("""
                        UPDATE migracion_lote SET estado = :estado, fin = NOW(), contadores = CAST(:c AS jsonb),
                            mensaje = :mensaje
                        WHERE id = :id
                        """)
                .param("estado", estado)
                .param("c", escribirJson(contadores))
                .param("mensaje", mensaje)
                .param("id", lote)
                .update();
    }

    private String escribirJson(Object valor) {
        try {
            return json.writeValueAsString(valor);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("No se pudo serializar el detalle de la migracion", e);
        }
    }

    private JsonNode leerJson(String texto) {
        if (texto == null) {
            return null;
        }
        try {
            return json.readTree(texto);
        } catch (JsonProcessingException e) {
            return null;
        }
    }

    private static String unir(JsonNode detalle, String campo) {
        if (detalle == null || !detalle.path(campo).isArray()) {
            return "";
        }
        List<String> partes = new ArrayList<>();
        detalle.path(campo).forEach(n -> partes.add(n.asText()));
        return String.join(" | ", partes);
    }

    private static String celda(String valor) {
        String v = valor == null ? "" : valor;
        return v.contains(";") || v.contains("\"") || v.contains("\n")
                ? "\"" + v.replace("\"", "\"\"") + "\""
                : v;
    }

    private static Instant instante(Timestamp ts) {
        return ts == null ? null : ts.toInstant();
    }

    private static long ms(long desdeNanos) {
        return (System.nanoTime() - desdeNanos) / 1_000_000;
    }

    @PreDestroy
    void detenerAlApagar() {
        cancelar.set(true);
        ejecutor.shutdownNow();
    }
}
