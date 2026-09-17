package com.dpworld.paycontrol.service;

import com.dpworld.paycontrol.graph.GraphException;
import com.dpworld.paycontrol.graph.SharePointListClient;
import com.dpworld.paycontrol.security.AuditService;
import com.dpworld.paycontrol.security.AuthenticatedUser;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.annotation.PreDestroy;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * Vuelve a buscar el Integral de los anticipos a los que les falta alguno.
 *
 * <p>Hace falta porque el Integral se busca una sola vez, al registrar, y es habitual que el BL o
 * el BK lleguen al cubo despues. Tambien recupera lo que la busqueda antigua no encontraba: BK
 * guardados como numero, la otra referencia, y cada documento de una referencia concatenada.
 *
 * <p>Candidatos: anticipos no anulados con algun documento reconocible en Referencia o
 * REFERENCIA_BK y con menos Integrales que documentos. Eso incluye los que no tienen ninguno y
 * los que tienen uno de tres. Un anticipo cuyos documentos comparten Integral seguira contando
 * como candidato, pero la pasada no lo tocara: solo escribe si encuentra algo nuevo.
 *
 * <p>Reglas:
 * <ul>
 *   <li><b>Lee de SharePoint, no del espejo.</b> El espejo no refleja una Referencia corregida a
 *       mano en SharePoint; la pasada toma la lista entera al empezar (unas pocas llamadas).</li>
 *   <li><b>Solo añade.</b> Conserva los Integrales que ya habia y agrega los nuevos. Un texto sin
 *       ningun Integral ("SIN INTEGRAL") se sustituye si se encuentra alguno.</li>
 *   <li><b>No pisa cambios concurrentes.</b> Antes de escribir relee el elemento; si su Integral
 *       cambio desde que se tomo la lista, lo deja.</li>
 *   <li><b>SharePoint primero, espejo despues</b>, y cada escritura auditada.</li>
 *   <li><b>Una pasada a la vez, en un hilo, cancelable.</b></li>
 * </ul>
 */
@Service
public class RebusquedaIntegralService {

    private static final Logger log = LoggerFactory.getLogger(RebusquedaIntegralService.class);

    private static final int ULTIMOS = 20;

    /** Actor con el que la pasada nocturna queda en la auditoria y en el panel. */
    static final String ACTOR_PROGRAMADO = "SISTEMA (programada)";

    private static final Duration VIGENCIA_RECUENTO = Duration.ofSeconds(15);

    private static final List<String> CAMPOS = List.of(
            "Referencia", "REFERENCIA_BK", "Integral", "Tipodeoperaci_x00f3_n", "Estado", "C_x00f3_digoAnticipo");

    private final BuscadorIntegral buscador;
    private final IntegralEnSegundoPlano escritor;
    private final SharePointListClient listClient;
    private final JdbcClient jdbc;
    private final AuditService audit;

    private final ExecutorService ejecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "rebusqueda-integral");
        t.setDaemon(true);
        return t;
    });

    private final AtomicBoolean enCurso = new AtomicBoolean(false);
    private final AtomicBoolean cancelar = new AtomicBoolean(false);
    private final AtomicInteger total = new AtomicInteger();
    private final AtomicInteger revisados = new AtomicInteger();
    private final AtomicInteger completados = new AtomicInteger();
    private final AtomicInteger sinCoincidencia = new AtomicInteger();
    private final AtomicInteger yaCompletos = new AtomicInteger();
    private final AtomicInteger omitidos = new AtomicInteger();
    private final AtomicInteger errores = new AtomicInteger();
    private final List<Hallazgo> ultimos = new ArrayList<>();
    private volatile String fase = "INACTIVA";
    private volatile String mensaje;
    private volatile String iniciadoPor;
    private volatile Instant iniciadoEn;
    private volatile Instant terminadoEn;

    private volatile Recuento recuento;

    public RebusquedaIntegralService(BuscadorIntegral buscador, IntegralEnSegundoPlano escritor,
                                     SharePointListClient listClient, JdbcClient jdbc, AuditService audit) {
        this.buscador = buscador;
        this.escritor = escritor;
        this.listClient = listClient;
        this.jdbc = jdbc;
        this.audit = audit;
    }

    public record Hallazgo(long anticipoSpId, String codigoAnticipo, String anterior, String integral,
                           List<String> detalle) {
    }

    /**
     * Foto de la pasada en curso o de la ultima. Los dos recuentos salen del espejo en el momento.
     *
     * @param fase INACTIVA, PREPARANDO, BUSCANDO, TERMINADA, DETENIDA o FALLIDA
     */
    public record Estado(boolean enCurso, String fase, String mensaje, long sinIntegral,
                         long posiblesIncompletos, int total, int revisados, int completados,
                         int sinCoincidencia, int yaCompletos, int omitidos, int errores,
                         String iniciadoPor, Instant iniciadoEn, Instant terminadoEn, List<Hallazgo> ultimos) {
    }

    private record Recuento(long sinIntegral, long posiblesIncompletos, Instant calculado) {
    }

    private record Candidato(long spId, String codigo, String bl, String bk, boolean exportacion, String integral) {
    }

    public Estado estado() {
        Recuento r = recontar();
        List<Hallazgo> copia;
        synchronized (ultimos) {
            copia = List.copyOf(ultimos);
        }
        return new Estado(enCurso.get(), fase, mensaje, r.sinIntegral(), r.posiblesIncompletos(), total.get(),
                revisados.get(), completados.get(), sinCoincidencia.get(), yaCompletos.get(), omitidos.get(),
                errores.get(), iniciadoPor, iniciadoEn, terminadoEn, copia);
    }

    public Estado iniciar(AuthenticatedUser admin) {
        return iniciar(admin.email());
    }

    /**
     * Pasada nocturna. No lanza nada si el Integral esta desactivado o si ya hay una pasada en
     * curso (una lanzada a mano a ultima hora, por ejemplo): la de la noche siguiente la recoge.
     */
    public void iniciarProgramada() {
        if (!buscador.habilitado() || enCurso.get()) {
            log.info("Rebusqueda nocturna de Integral omitida: habilitado={} enCurso={}",
                    buscador.habilitado(), enCurso.get());
            return;
        }
        try {
            iniciar(ACTOR_PROGRAMADO);
        } catch (ReglaNegocioException e) {
            log.info("Rebusqueda nocturna de Integral omitida: {}", e.getMessage());
        }
    }

    private Estado iniciar(String actor) {
        if (!buscador.habilitado()) {
            throw new ReglaNegocioException("La búsqueda de Integral está desactivada (INTEGRAL_ENABLED=false)");
        }
        if (!enCurso.compareAndSet(false, true)) {
            throw new ReglaNegocioException("Ya hay una búsqueda de Integrales en curso");
        }
        cancelar.set(false);
        for (AtomicInteger contador : List.of(total, revisados, completados, sinCoincidencia, yaCompletos,
                omitidos, errores)) {
            contador.set(0);
        }
        synchronized (ultimos) {
            ultimos.clear();
        }
        fase = "PREPARANDO";
        mensaje = null;
        iniciadoPor = actor;
        iniciadoEn = Instant.now();
        terminadoEn = null;
        audit.ok(actor, "INTEGRAL_REBUSQUEDA_INICIADA", "anticipo", Map.of());

        try {
            ejecutor.execute(() -> ejecutar(actor));
        } catch (RuntimeException e) {
            enCurso.set(false);
            fase = "FALLIDA";
            throw e;
        }
        return estado();
    }

    public Estado cancelar() {
        if (enCurso.get()) {
            cancelar.set(true);
        }
        return estado();
    }

    private void ejecutar(String actor) {
        long inicio = System.nanoTime();
        try {
            if (!buscador.prepararIndice()) {
                fase = "FALLIDA";
                mensaje = "No se pudo leer el libro del cubo. Revise la credencial de Microsoft y vuelva a intentarlo.";
                return;
            }
            List<Candidato> candidatos = candidatosDeSharePoint();
            total.set(candidatos.size());
            log.info("Rebusqueda de Integral iniciada por {}: {} candidatos", actor, candidatos.size());
            fase = "BUSCANDO";

            for (Candidato c : candidatos) {
                if (cancelar.get()) {
                    break;
                }
                try {
                    procesar(c, actor);
                } catch (Exception e) {
                    errores.incrementAndGet();
                    log.warn("Rebusqueda de Integral: fallo el anticipo {}: {}", c.spId(), e.getMessage());
                } finally {
                    revisados.incrementAndGet();
                }
            }
            fase = cancelar.get() ? "DETENIDA" : "TERMINADA";
        } catch (Exception e) {
            fase = "FALLIDA";
            mensaje = "La búsqueda se interrumpió: " + e.getMessage();
            log.warn("Rebusqueda de Integral interrumpida: {}", e.getMessage());
        } finally {
            terminadoEn = Instant.now();
            recuento = null;
            enCurso.set(false);
            log.info("Rebusqueda de Integral {} en {} s: revisados={}/{} completados={} sinCoincidencia={} "
                            + "yaCompletos={} omitidos={} errores={}",
                    fase, (System.nanoTime() - inicio) / 1_000_000_000, revisados.get(), total.get(),
                    completados.get(), sinCoincidencia.get(), yaCompletos.get(), omitidos.get(), errores.get());
            audit.ok(actor, "INTEGRAL_REBUSQUEDA_TERMINADA", "anticipo", Map.of(
                    "fase", fase, "revisados", revisados.get(), "completados", completados.get(),
                    "errores", errores.get()));
        }
    }

    private List<Candidato> candidatosDeSharePoint() {
        List<Candidato> candidatos = new ArrayList<>();
        String siguiente = null;
        do {
            SharePointListClient.Pagina pagina = listClient.listarAnticiposConCampos(CAMPOS, siguiente);
            for (JsonNode item : pagina.elementos()) {
                JsonNode f = item.path("fields");
                String estado = f.path("Estado").asText("");
                String bl = f.path("Referencia").asText("");
                String bk = f.path("REFERENCIA_BK").asText("");
                String integral = f.path("Integral").asText("").trim();
                boolean exportacion = "Exportación".equalsIgnoreCase(f.path("Tipodeoperaci_x00f3_n").asText(""));
                if ("Anulado".equalsIgnoreCase(estado) || !necesitaBusqueda(bl, bk, exportacion, integral)) {
                    continue;
                }
                candidatos.add(new Candidato(Long.parseLong(item.path("id").asText()),
                        f.path("C_x00f3_digoAnticipo").asText(null), bl, bk, exportacion, integral));
            }
            siguiente = pagina.siguienteEnlace();
        } while (siguiente != null && !siguiente.isBlank() && !cancelar.get());
        // Los mas recientes primero: son los que alguien esta esperando.
        candidatos.sort(Comparator.comparingLong(Candidato::spId).reversed());
        return candidatos;
    }

    static boolean necesitaBusqueda(String bl, String bk, boolean exportacion, String integral) {
        int documentos = exportacion
                ? ReferenciasDocumento.contarDocumentos(bk, bl)
                : ReferenciasDocumento.contarDocumentos(bl, bk);
        return documentos > 0 && ReferenciasDocumento.integrales(integral).size() < documentos;
    }

    private void procesar(Candidato c, String actor) {
        BuscadorIntegral.Resultado resultado = buscador.buscar(c.bl(), c.bk(), c.exportacion(), false);
        if (resultado.integrales().isEmpty()) {
            sinCoincidencia.incrementAndGet();
            return;
        }
        String actualMayus = c.integral().toUpperCase(Locale.ROOT);
        List<String> nuevas = resultado.integrales().stream()
                .filter(i -> !actualMayus.contains(i.toUpperCase(Locale.ROOT)))
                .toList();
        if (nuevas.isEmpty()) {
            yaCompletos.incrementAndGet();
            return;
        }

        // Pudo cambiar desde que se leyo la lista: una persona, la sincronizacion, otro anticipo.
        String ahora;
        try {
            JsonNode item = listClient.obtenerAnticipo(c.spId());
            ahora = item == null ? "" : item.path("fields").path("Integral").asText("").trim();
        } catch (GraphException e) {
            if (e.esElementoInexistente()) {
                omitidos.incrementAndGet();
                return;
            }
            throw e;
        }
        if (!ahora.equals(c.integral())) {
            omitidos.incrementAndGet();
            log.info("Rebusqueda de Integral: el Integral del anticipo {} cambio durante la pasada; no se toca", c.spId());
            return;
        }

        List<String> combinadas = new ArrayList<>(ReferenciasDocumento.integrales(c.integral()));
        combinadas.addAll(nuevas);
        String valor = BuscadorIntegral.unir(combinadas);
        escritor.escribir(c.spId(), valor);
        completados.incrementAndGet();

        List<String> detalle = resultado.coincidencias().stream().map(BuscadorIntegral.Coincidencia::describir).toList();
        audit.ok(actor, "INTEGRAL_REBUSCADO", "anticipo/" + c.spId(), Map.of(
                "anterior", c.integral(), "integral", valor, "coincidencias", detalle));
        synchronized (ultimos) {
            ultimos.add(0, new Hallazgo(c.spId(), c.codigo(), c.integral().isEmpty() ? null : c.integral(), valor, detalle));
            if (ultimos.size() > ULTIMOS) {
                ultimos.remove(ultimos.size() - 1);
            }
        }
    }

    /** Cuantos quedan, desde el espejo. Se cachea unos segundos porque el panel pregunta a menudo. */
    private Recuento recontar() {
        Recuento r = recuento;
        if (r != null && Instant.now().isBefore(r.calculado().plus(VIGENCIA_RECUENTO))) {
            return r;
        }
        long[] cuentas = new long[2];
        jdbc.sql("""
                        SELECT referencia_bl, referencia_bk, tipo_operacion, integral FROM anticipo
                        WHERE COALESCE(estado, '') <> 'Anulado'
                        """)
                .query(rs -> {
                    boolean exportacion = "Exportación".equalsIgnoreCase(rs.getString("tipo_operacion"));
                    String integral = rs.getString("integral");
                    if (necesitaBusqueda(rs.getString("referencia_bl"), rs.getString("referencia_bk"),
                            exportacion, integral)) {
                        cuentas[ReferenciasDocumento.integrales(integral).isEmpty() ? 0 : 1]++;
                    }
                });
        r = new Recuento(cuentas[0], cuentas[1], Instant.now());
        recuento = r;
        return r;
    }

    @PreDestroy
    void detener() {
        cancelar.set(true);
        ejecutor.shutdownNow();
    }
}
