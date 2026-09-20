package com.dpworld.paycontrol.diag;

import com.dpworld.paycontrol.service.MigracionHistoricoService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * TAREA TEMPORAL (borrar al terminar la Fase 3). Lanza la copia completa al arrancar, para dejarla
 * corriendo de noche sin tener que pulsar el boton.
 *
 * <p>Si el contenedor se reinicia, vuelve a lanzarla: retoma donde se quedo y no duplica, porque
 * cada anticipo lleva su fila de control y {@code ID_Origen} es unico en el historico.
 */
@Component
@ConditionalOnProperty(name = "diag.copia", havingValue = "true")
public class LanzarCopiaCompleta implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(LanzarCopiaCompleta.class);

    private final MigracionHistoricoService migracion;

    public LanzarCopiaCompleta(MigracionHistoricoService migracion) {
        this.migracion = migracion;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (migracion.progreso().enCurso()) {
            log.info("COPIA: ya hay una operacion en curso, no se lanza otra");
            return;
        }
        try {
            MigracionHistoricoService.Progreso p = migracion.migrarTodo("consola-mantenimiento");
            log.info("COPIA: lote {} lanzado", p.loteId());
        } catch (RuntimeException e) {
            log.warn("COPIA: no se pudo lanzar: {}", e.getMessage());
        }
    }
}
