package com.dpworld.paycontrol.service;

import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.stereotype.Component;

/**
 * Reconciliacion puntual del espejo contra SharePoint, sin pasar por la API.
 *
 * <p>Existe porque la operacion equivalente vive en {@code /api/v1/admin/**} y exige el token
 * de un administrador. Eso esta bien para el uso corriente, pero convierte una tarea de
 * mantenimiento en un tramite de copiar credenciales. Aqui se ejecuta con las mismas
 * credenciales de servicio que ya usa la aplicacion.
 *
 * <p>Termina el proceso al acabar: es una tarea, no un servidor. Arranquelo en un puerto
 * efimero para no chocar con la instancia que este sirviendo.
 *
 * <pre>
 * .\scripts\reconciliar.ps1
 * </pre>
 */
@Component
@ConditionalOnProperty(name = "paycontrol.sync.reconciliar-al-arrancar", havingValue = "true")
public class ReconciliacionRunner implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(ReconciliacionRunner.class);

    private final SincronizacionService sincronizacion;
    private final AprobadorReglaService aprobadores;
    private final ConfigurableApplicationContext contexto;

    public ReconciliacionRunner(SincronizacionService sincronizacion,
                                AprobadorReglaService aprobadores,
                                ConfigurableApplicationContext contexto) {
        this.sincronizacion = sincronizacion;
        this.aprobadores = aprobadores;
        this.contexto = contexto;
    }

    @Override
    public void run(ApplicationArguments args) {
        log.info("Reconciliacion puntual: comparando el espejo con SharePoint...");
        int resultado = 0;
        try {
            SincronizacionService.Resultado anticipos = sincronizacion.backfillAnticipos();
            log.info("Anticipos: {} procesados. {}", anticipos.procesados(),
                    anticipos.detalle() == null ? "Sin bajas que retirar." : anticipos.detalle());

            SincronizacionService.Resultado catalogos = sincronizacion.sincronizarEjecutivos();
            log.info("Catalogos: {}", catalogos.detalle());

            // Un aprobador cuyo correo no se resuelve no da error: se omite de la cadena y la
            // solicitud sigue su curso sin el. Comprobarlo aqui lo saca a la luz antes de que
            // alguien registre un anticipo que nadie tiene que aprobar.
            List<AprobadorReglaService.Regla> irresolubles = aprobadores.verificar();
            if (irresolubles.isEmpty()) {
                log.info("Aprobadores: todos los activos se resuelven en SharePoint.");
            } else {
                log.warn("Aprobadores: {} no se pueden resolver y NO llegaran a la cadena:",
                        irresolubles.size());
                irresolubles.forEach(r -> log.warn("   {} ({})", r.email(), r.areaClave()));
            }

            log.info("Reconciliacion terminada correctamente.");
        } catch (Exception e) {
            // Traza completa a proposito: es una ejecucion manual y quien la lanzo necesita
            // saber exactamente que fallo, no solo que fallo.
            log.error("La reconciliacion no pudo completarse: {}", e.getMessage(), e);
            resultado = 1;
        }

        // La aplicacion sigue siendo un servidor web y no terminaria sola. Se cierra aqui, con
        // un codigo de salida que distingue el exito del fallo para quien la automatice.
        final int codigo = resultado;
        System.exit(SpringApplication.exit(contexto, () -> codigo));
    }
}
