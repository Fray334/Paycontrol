package com.dpworld.paycontrol.service;

import com.dpworld.paycontrol.config.PaycontrolProperties;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Guarda los dos topes del modelo: 15 llamadas por minuto y 500 al dia.
 *
 * <p>Pasarse del limite por minuto no da un error distinto de «el modelo esta ocupado», asi que
 * la unica forma de distinguir un problema real de un exceso propio es no cometerlo: las llamadas
 * salen espaciadas, nunca a rafagas. El reparto uniforme (una cada cuatro segundos con el tope de
 * fabrica) tambien evita el patron que mas 429 provoca, que es agotar el minuto en dos segundos y
 * quedarse esperando cincuenta y ocho.
 *
 * <p>El tope diario se lleva en la base y no en memoria: si el backend se reinicia a media tarde,
 * el contador no puede empezar de cero o se agotaria la cuota sin darse cuenta.
 */
@Component
public class LimitadorGemini {

    private static final Logger log = LoggerFactory.getLogger(LimitadorGemini.class);
    private static final ZoneId LIMA = ZoneId.of("America/Lima");

    private final JdbcClient jdbc;
    private final PaycontrolProperties props;

    /** Momento en que se permite la siguiente llamada. */
    private long proximaPermitidaNanos;

    public LimitadorGemini(JdbcClient jdbc, PaycontrolProperties props) {
        this.jdbc = jdbc;
        this.props = props;
    }

    public record Uso(LocalDate dia, int llamadas, long tokensEntrada, long tokensSalida,
                      int documentos, int desdeCache, int reintentos, int cuotaDiaria) {

        public int restantes() {
            return Math.max(cuotaDiaria - llamadas, 0);
        }
    }

    /**
     * Espera lo necesario para no exceder las llamadas por minuto y reserva el turno.
     *
     * @throws ReglaNegocioException si ya no queda cuota diaria
     */
    public void reservarTurno() {
        if (uso().restantes() <= 0) {
            throw new ReglaNegocioException("Se agotó la cuota diaria de lectura automática ("
                    + props.gemini().llamadasPorDia() + " llamadas). Vuelva a intentarlo mañana "
                    + "o rinda adjuntando las facturas sin lectura automática.");
        }
        long espera;
        synchronized (this) {
            long ahora = System.nanoTime();
            long intervalo = Duration.ofMinutes(1).toNanos() / Math.max(props.gemini().llamadasPorMinuto(), 1);
            long turno = Math.max(ahora, proximaPermitidaNanos);
            proximaPermitidaNanos = turno + intervalo;
            espera = turno - ahora;
        }
        if (espera > 0) {
            dormir(Duration.ofNanos(espera));
        }
    }

    /** Devuelve el turno cuando la llamada no llego a hacerse. */
    public synchronized void devolverTurno() {
        long intervalo = Duration.ofMinutes(1).toNanos() / Math.max(props.gemini().llamadasPorMinuto(), 1);
        proximaPermitidaNanos = Math.max(proximaPermitidaNanos - intervalo, System.nanoTime());
    }

    public void registrarLlamada(int tokensEntrada, int tokensSalida, int documentos, int reintentos) {
        jdbc.sql("""
                        INSERT INTO gemini_uso_diario (dia, llamadas, tokens_entrada, tokens_salida,
                                                       documentos, reintentos)
                        VALUES (:dia, 1, :entrada, :salida, :docs, :reintentos)
                        ON CONFLICT (dia) DO UPDATE SET
                            llamadas = gemini_uso_diario.llamadas + 1,
                            tokens_entrada = gemini_uso_diario.tokens_entrada + EXCLUDED.tokens_entrada,
                            tokens_salida = gemini_uso_diario.tokens_salida + EXCLUDED.tokens_salida,
                            documentos = gemini_uso_diario.documentos + EXCLUDED.documentos,
                            reintentos = gemini_uso_diario.reintentos + EXCLUDED.reintentos,
                            actualizado_en = NOW()
                        """)
                .param("dia", hoy())
                .param("entrada", tokensEntrada)
                .param("salida", tokensSalida)
                .param("docs", documentos)
                .param("reintentos", reintentos)
                .update();
    }

    public void registrarCache(int documentos) {
        if (documentos <= 0) {
            return;
        }
        jdbc.sql("""
                        INSERT INTO gemini_uso_diario (dia, desde_cache) VALUES (:dia, :docs)
                        ON CONFLICT (dia) DO UPDATE SET
                            desde_cache = gemini_uso_diario.desde_cache + EXCLUDED.desde_cache,
                            actualizado_en = NOW()
                        """)
                .param("dia", hoy())
                .param("docs", documentos)
                .update();
    }

    public Uso uso() {
        LocalDate dia = hoy();
        return jdbc.sql("""
                        SELECT llamadas, tokens_entrada, tokens_salida, documentos, desde_cache, reintentos
                        FROM gemini_uso_diario WHERE dia = :dia
                        """)
                .param("dia", dia)
                .query((rs, n) -> new Uso(dia, rs.getInt("llamadas"), rs.getLong("tokens_entrada"),
                        rs.getLong("tokens_salida"), rs.getInt("documentos"), rs.getInt("desde_cache"),
                        rs.getInt("reintentos"), props.gemini().llamadasPorDia()))
                .optional()
                .orElseGet(() -> new Uso(dia, 0, 0, 0, 0, 0, 0, props.gemini().llamadasPorDia()));
    }

    /** Avisa una vez cuando queda poca cuota, para que no sorprenda a media tarde. */
    public void avisarSiQuedaPoca() {
        Uso u = uso();
        if (u.restantes() > 0 && u.restantes() <= Math.max(u.cuotaDiaria() / 10, 5)) {
            log.warn("Quedan {} llamadas de Gemini para hoy de {}", u.restantes(), u.cuotaDiaria());
        }
    }

    static void dormir(Duration duracion) {
        try {
            Thread.sleep(Math.max(duracion.toMillis(), 0));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ReglaNegocioException("La lectura automática se interrumpió");
        }
    }

    private static LocalDate hoy() {
        return LocalDate.now(LIMA);
    }
}
