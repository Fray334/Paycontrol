package com.dpworld.paycontrol.service;

import com.dpworld.paycontrol.config.PaycontrolProperties;
import com.dpworld.paycontrol.repo.FacturaStagingRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Tareas periodicas.
 *
 * <p>La sincronizacion incremental esta desactivada por defecto: sin credenciales de
 * Microsoft solo generaria errores cada pocos minutos. Se habilita con
 * {@code SYNC_ENABLED=true} cuando los refresh tokens esten operativos.
 */
@Component
public class SincronizacionProgramada {

    private static final Logger log = LoggerFactory.getLogger(SincronizacionProgramada.class);

    private final SincronizacionService sincronizacion;
    private final FacturaStagingRepository staging;
    private final JdbcClient jdbc;
    private final PaycontrolProperties props;

    public SincronizacionProgramada(SincronizacionService sincronizacion,
                                    FacturaStagingRepository staging,
                                    JdbcClient jdbc,
                                    PaycontrolProperties props) {
        this.sincronizacion = sincronizacion;
        this.staging = staging;
        this.jdbc = jdbc;
        this.props = props;
    }

    @Scheduled(fixedDelayString = "${paycontrol.sync.intervalo-ms:300000}", initialDelay = 60_000)
    public void traerCambiosDeSharePoint() {
        if (!props.sync().enabled()) {
            return;
        }
        try {
            sincronizacion.sincronizarIncremental();
        } catch (Exception e) {
            // Un fallo puntual no debe detener la programacion: se anota y se reintenta.
            log.warn("Fallo la sincronizacion incremental: {}", e.getMessage());
            jdbc.sql("UPDATE sync_state SET ultimo_error = :e, ultima_ejecucion = NOW() WHERE clave = 'ANTICIPOS'")
                    .param("e", recortar(e.getMessage()))
                    .update();
        }
    }

    /**
     * Pasada completa de reconciliacion.
     *
     * <p>No sustituye a la incremental, la respalda. La consulta incremental depende de un
     * enlace que Graph puede invalidar; cuando eso ocurre se reanuda desde un punto de
     * partida nuevo y las bajas del hueco no se anuncian nunca. Esta pasada compara el espejo
     * entero contra el origen y arregla cualquier desvio acumulado, venga de donde venga.
     *
     * <p>Por defecto de madrugada, porque recorre la lista completa.
     */
    @Scheduled(cron = "${paycontrol.sync.cron-reconciliacion:0 30 3 * * *}")
    public void reconciliarConSharePoint() {
        if (!props.sync().enabled()) {
            return;
        }
        try {
            SincronizacionService.Resultado resultado = sincronizacion.backfillAnticipos();
            log.info("Reconciliacion diaria completada: {}", resultado);
        } catch (Exception e) {
            log.warn("Fallo la reconciliacion diaria: {}", e.getMessage());
        }
    }

    /** Libera los archivos de envios que nadie llego a confirmar. */
    @Scheduled(fixedDelay = 1_800_000, initialDelay = 300_000)
    public void limpiarArchivosCaducados() {
        try {
            int eliminados = staging.eliminarCaducados();
            if (eliminados > 0) {
                log.info("Se liberaron {} archivos de factura caducados", eliminados);
            }
        } catch (Exception e) {
            log.warn("No se pudieron limpiar los archivos caducados: {}", e.getMessage());
        }
    }

    /** Retira las claves de idempotencia vencidas. */
    @Scheduled(fixedDelay = 3_600_000, initialDelay = 600_000)
    public void limpiarClavesIdempotencia() {
        try {
            jdbc.sql("DELETE FROM idempotency_key WHERE expira_en < NOW()").update();
        } catch (Exception e) {
            log.warn("No se pudieron limpiar las claves de idempotencia: {}", e.getMessage());
        }
    }

    private static String recortar(String valor) {
        if (valor == null) {
            return "error desconocido";
        }
        return valor.length() > 500 ? valor.substring(0, 500) : valor;
    }
}
