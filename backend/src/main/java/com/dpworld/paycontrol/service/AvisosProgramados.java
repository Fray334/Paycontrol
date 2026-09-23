package com.dpworld.paycontrol.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Calendario de los avisos de pendientes. Cada tarea comprueba el modo por dentro: mientras los
 * avisos esten en PRUEBA o APAGADO no sale nada, aunque el calendario siga corriendo.
 */
@Component
public class AvisosProgramados {

    private static final Logger log = LoggerFactory.getLogger(AvisosProgramados.class);

    private final AvisoPendientesService avisos;

    public AvisosProgramados(AvisoPendientesService avisos) {
        this.avisos = avisos;
    }

    /** Resumen semanal: lunes a las 8:00 de Lima, al empezar la semana laboral. */
    @Scheduled(cron = "${paycontrol.avisos.cron-semanal:0 0 8 * * MON}", zone = "America/Lima")
    public void resumenSemanal() {
        try {
            avisos.enviarResumenSemanal();
        } catch (Exception e) {
            log.warn("Fallo el resumen semanal de pendientes: {}", e.getMessage());
        }
    }

    /**
     * Cada dia a las 8:05: primero se dan por pagados los que llevan 5 dias sin respuesta —asi el
     * recordatorio de hoy ya los cuenta como pendientes de factura— y despues salen los
     * recordatorios de vencimiento.
     */
    @Scheduled(cron = "${paycontrol.avisos.cron-diario:0 5 8 * * *}", zone = "America/Lima")
    public void tareasDiarias() {
        try {
            avisos.suponerPagos();
            avisos.enviarRecordatorios();
        } catch (Exception e) {
            log.warn("Fallaron las tareas diarias de avisos: {}", e.getMessage());
        }
    }
}
