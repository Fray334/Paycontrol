package com.dpworld.paycontrol.service;

import com.dpworld.paycontrol.graph.SharePointListClient;
import com.dpworld.paycontrol.security.AuditService;
import jakarta.annotation.PreDestroy;
import java.util.Map;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Completa el Integral de un anticipo despues de responder a quien lo registro.
 *
 * <p>Existe porque la busqueda en el libro de Excel era el 77 % del envio: 7,7 s de 10 medidos
 * el 2026-09-14. El alta, el codigo y los aprobadores siguen siendo sincronos —la confirmacion
 * los muestra y el correo los usa—; solo el Integral llega segundos despues.
 *
 * <p>Si el anticipo trae varios BL/BK se escriben todos los Integrales encontrados, unidos con
 * " - " (ver {@link BuscadorIntegral}).
 *
 * <p>Tres reglas que no conviene tocar:
 * <ul>
 *   <li><b>SharePoint primero, espejo despues</b>, como en el resto del sistema. Si la escritura en
 *       SharePoint falla no se toca el espejo: la sincronizacion incremental no podria corregir
 *       un dato que SharePoint nunca tuvo.</li>
 *   <li><b>No arranca hasta que el alta esta confirmada en base de datos.</b> Si corriera antes,
 *       podria actualizar una fila del espejo que todavia no existe.</li>
 *   <li><b>Conserva el identificador de peticion</b> en el log, para poder seguir un anticipo
 *       desde el alta hasta su Integral aunque ocurran en hilos distintos.</li>
 * </ul>
 *
 * <p>El ejecutor es propio y no un bean: declarar un ejecutor global desactivaria el que Spring
 * configura por su cuenta, y eso afectaria a cosas que nada tienen que ver con el Integral.
 */
@Service
public class IntegralEnSegundoPlano {

    private static final Logger log = LoggerFactory.getLogger(IntegralEnSegundoPlano.class);

    private final BuscadorIntegral buscador;
    private final SharePointListClient listClient;
    private final JdbcClient jdbc;
    private final AuditService audit;

    /**
     * Pocos hilos a proposito: el libro de Excel admite mal la concurrencia y Graph limita por
     * inquilino. Con la cola llena la tarea corre en el hilo que la pide, lo que degrada a
     * sincrono en vez de perder un Integral.
     */
    private final ThreadPoolExecutor ejecutor = new ThreadPoolExecutor(
            2, 2, 60, TimeUnit.SECONDS, new LinkedBlockingQueue<>(200), hilos(),
            new ThreadPoolExecutor.CallerRunsPolicy());

    public IntegralEnSegundoPlano(BuscadorIntegral buscador, SharePointListClient listClient,
                                  JdbcClient jdbc, AuditService audit) {
        this.buscador = buscador;
        this.listClient = listClient;
        this.jdbc = jdbc;
        this.audit = audit;
    }

    /**
     * Programa la busqueda. Vuelve de inmediato.
     *
     * <p>Recibe las dos referencias: el tipo de operacion solo decide cual se prueba primero.
     */
    public void completar(long spId, String bl, String bk, boolean exportacion) {
        if ((bl == null || bl.isBlank()) && (bk == null || bk.isBlank())) {
            return;
        }
        Map<String, String> contexto = MDC.getCopyOfContextMap();
        Runnable tarea = () -> {
            if (contexto != null) {
                MDC.setContextMap(contexto);
            }
            try {
                resolver(spId, bl, bk, exportacion);
            } finally {
                MDC.clear();
            }
        };

        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    ejecutor.execute(tarea);
                }
            });
        } else {
            ejecutor.execute(tarea);
        }
    }

    private void resolver(long spId, String bl, String bk, boolean exportacion) {
        long inicio = System.nanoTime();
        BuscadorIntegral.Resultado resultado;
        try {
            resultado = buscador.buscar(bl, bk, exportacion, true);
        } catch (Exception e) {
            log.warn("Integral en segundo plano: fallo la busqueda del anticipo {}: {}", spId, e.getMessage());
            audit.error(null, "INTEGRAL_NO_RESUELTO", "anticipo/" + spId,
                    Map.of("motivo", String.valueOf(e.getMessage())));
            return;
        }
        long busqueda = ms(inicio);

        if (resultado.integrales().isEmpty()) {
            log.info("Integral en segundo plano (ms): anticipo={} busqueda={} resultado=no encontrado sinCoincidencia={}",
                    spId, busqueda, resultado.sinCoincidencia());
            return;
        }
        String integral = BuscadorIntegral.unir(resultado.integrales());

        long escritura = System.nanoTime();
        try {
            escribir(spId, integral);
        } catch (Exception e) {
            log.error("Integral en segundo plano: el anticipo {} no se pudo actualizar en SharePoint: {}",
                    spId, e.getMessage());
            audit.error(null, "INTEGRAL_NO_ESCRITO", "anticipo/" + spId,
                    Map.of("integral", integral, "motivo", String.valueOf(e.getMessage())));
            return;
        }

        log.info("Integral en segundo plano (ms): anticipo={} busqueda={} escritura={} integral={} coincidencias={} sinCoincidencia={}",
                spId, busqueda, ms(escritura), integral,
                resultado.coincidencias().stream().map(BuscadorIntegral.Coincidencia::describir).toList(),
                resultado.sinCoincidencia());
    }

    /**
     * Escribe el Integral en SharePoint y, solo si eso funciono, en el espejo. Lanza la excepcion
     * de SharePoint tal cual: decidir que hacer con ella es de quien llama.
     */
    public void escribir(long spId, String integral) {
        listClient.actualizarAnticipo(spId, Map.of("Integral", integral));
        jdbc.sql("UPDATE anticipo SET integral = :integral WHERE sp_id = :id")
                .param("integral", integral)
                .param("id", spId)
                .update();
    }

    @PreDestroy
    void detener() {
        // Deja terminar lo que esta en curso: un apagado ordenado no deberia perder Integrales.
        ejecutor.shutdown();
        try {
            if (!ejecutor.awaitTermination(30, TimeUnit.SECONDS)) {
                ejecutor.shutdownNow();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            ejecutor.shutdownNow();
        }
    }

    private static long ms(long desdeNanos) {
        return (System.nanoTime() - desdeNanos) / 1_000_000;
    }

    private static java.util.concurrent.ThreadFactory hilos() {
        AtomicInteger n = new AtomicInteger();
        return r -> {
            Thread t = new Thread(r, "integral-" + n.incrementAndGet());
            t.setDaemon(true);
            return t;
        };
    }
}
