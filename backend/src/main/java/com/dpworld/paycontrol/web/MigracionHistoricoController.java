package com.dpworld.paycontrol.web;

import com.dpworld.paycontrol.security.AuthenticatedUser;
import com.dpworld.paycontrol.service.MigracionHistoricoService;
import jakarta.validation.constraints.Pattern;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Migracion de anticipos rendidos a Historico_Anticipos. Solo administradores: todo
 * {@code /api/v1/admin/**} exige el rol ADMIN (SecurityConfig).
 */
@RestController
@RequestMapping("/api/v1/admin/historico")
@Validated
public class MigracionHistoricoController {

    private final MigracionHistoricoService migracion;

    public MigracionHistoricoController(MigracionHistoricoService migracion) {
        this.migracion = migracion;
    }

    @GetMapping
    public MigracionHistoricoService.Estado estado() {
        return migracion.estado();
    }

    /** Fase 1: recorre lo pendiente sin escribir nada en SharePoint. */
    @PostMapping("/simular")
    public MigracionHistoricoService.Progreso simular(@AuthenticationPrincipal AuthenticatedUser admin) {
        return migracion.simular(admin);
    }

    /**
     * Fase 2: migra 10 anticipos elegidos de la ultima simulacion (5 antiguos y 5 entre recientes y
     * de antiguedad media, incluidos los valores de «Tipo de operacion» que el historico no tenia).
     */
    @PostMapping("/piloto")
    public MigracionHistoricoService.Progreso piloto(@AuthenticationPrincipal AuthenticatedUser admin) {
        return migracion.piloto(admin);
    }

    /** Fase 3: todo lo que quede pendiente segun la ultima simulacion. */
    @PostMapping("/migrar")
    public MigracionHistoricoService.Progreso migrar(@AuthenticationPrincipal AuthenticatedUser admin) {
        return migracion.migrarTodo(admin);
    }

    /** Vuelve sobre los que quedaron a medias o fallaron, retomandolos donde se quedaron. */
    @PostMapping("/reintentar")
    public MigracionHistoricoService.Progreso reintentar(@AuthenticationPrincipal AuthenticatedUser admin) {
        return migracion.reintentarFallidos(admin);
    }

    /** Fase 7: cuantos estan listos para retirar del origen, cuantos desfasados y cuantos retirados. */
    @GetMapping("/retiro")
    public MigracionHistoricoService.EstadoRetiro estadoRetiro() {
        return migracion.estadoRetiro();
    }

    public record RetiroRequest(String confirmacion) {
    }

    /**
     * Retira del origen lo verificado (a la papelera de reciclaje, 93 dias). Hay que escribir
     * RETIRAR en el cuerpo: un clic suelto no basta para quitar algo de la lista de trabajo.
     */
    @PostMapping("/retirar")
    public MigracionHistoricoService.Progreso retirar(@AuthenticationPrincipal AuthenticatedUser admin,
                                                      @org.springframework.web.bind.annotation.RequestBody RetiroRequest peticion) {
        return migracion.retirar(admin, peticion == null ? null : peticion.confirmacion());
    }

    @PostMapping("/detener")
    public MigracionHistoricoService.Progreso detener() {
        return migracion.detener();
    }

    @GetMapping("/lotes/{id}/eventos")
    public MigracionHistoricoService.PaginaEventos eventos(
            @PathVariable long id,
            @RequestParam(defaultValue = "") @Pattern(regexp = "[A-Z_]{0,30}") String resultado,
            @RequestParam(defaultValue = "0") int pagina,
            @RequestParam(defaultValue = "50") int tamano) {
        return migracion.eventos(id, resultado, pagina, tamano);
    }

    @GetMapping("/lotes/{id}/reporte.csv")
    public ResponseEntity<byte[]> reporte(@PathVariable long id) {
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"migracion-lote-" + id + ".csv\"")
                .contentType(new MediaType("text", "csv", java.nio.charset.StandardCharsets.UTF_8))
                .body(migracion.reporteCsv(id));
    }
}
