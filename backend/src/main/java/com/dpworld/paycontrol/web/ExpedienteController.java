package com.dpworld.paycontrol.web;

import com.dpworld.paycontrol.security.AuthenticatedUser;
import com.dpworld.paycontrol.security.AuthenticatedUser.Role;
import com.dpworld.paycontrol.service.ExpedienteService;
import com.dpworld.paycontrol.service.ReglaNegocioException;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Bandejas del flujo documental y transiciones entre areas.
 *
 * <p>El rol se comprueba en el servicio, no aqui: la misma transicion se puede alcanzar desde la
 * bandeja o desde el detalle del anticipo, y dejar la comprobacion en un solo sitio evita que una
 * de las dos rutas se quede sin ella.
 */
@RestController
@RequestMapping("/api/v1/expedientes")
@Validated
public class ExpedienteController {

    private final ExpedienteService expedientes;

    public ExpedienteController(ExpedienteService expedientes) {
        this.expedientes = expedientes;
    }

    public record Accion(@Size(max = 2000) String comentario) {
    }

    /** @param bandeja costos | mesa-partes | contabilidad */
    @GetMapping("/bandeja/{bandeja}")
    public List<ExpedienteService.FilaBandeja> bandeja(
            @PathVariable String bandeja,
            @AuthenticationPrincipal AuthenticatedUser usuario) {
        return expedientes.bandeja(aRol(bandeja), usuario);
    }

    /** Contadores para la navegacion: cuantos expedientes esperan en cada bandeja del usuario. */
    @GetMapping("/conteos")
    public Map<String, Integer> conteos(@AuthenticationPrincipal AuthenticatedUser usuario) {
        return expedientes.conteos(usuario);
    }

    @GetMapping("/{anticipoId}")
    public Map<String, Object> detalle(@PathVariable long anticipoId) {
        String estado = expedientes.estadoActual(anticipoId);
        return Map.of(
                "estado", estado == null ? "" : estado,
                "etiqueta", ExpedienteService.etiqueta(estado),
                "historial", expedientes.historial(anticipoId));
    }

    @PostMapping("/{anticipoId}/observar")
    public Map<String, Object> observar(@PathVariable long anticipoId,
                                        @RequestBody Accion accion,
                                        @AuthenticationPrincipal AuthenticatedUser usuario) {
        expedientes.observar(anticipoId, accion.comentario(), usuario);
        return detalle(anticipoId);
    }

    @PostMapping("/{anticipoId}/devolver-al-rendidor")
    public Map<String, Object> devolverAlRendidor(@PathVariable long anticipoId,
                                                  @RequestBody Accion accion,
                                                  @AuthenticationPrincipal AuthenticatedUser usuario) {
        expedientes.devolverAlRendidor(anticipoId, accion.comentario(), usuario);
        return detalle(anticipoId);
    }

    @PostMapping("/{anticipoId}/devolver")
    public Map<String, Object> devolver(@PathVariable long anticipoId,
                                        @RequestBody Accion accion,
                                        @AuthenticationPrincipal AuthenticatedUser usuario) {
        expedientes.devolverAlAreaAnterior(anticipoId, accion.comentario(), usuario);
        return detalle(anticipoId);
    }

    @PostMapping("/{anticipoId}/enviar-a-mesa-de-partes")
    public Map<String, Object> aMesaDePartes(@PathVariable long anticipoId,
                                             @RequestBody Accion accion,
                                             @AuthenticationPrincipal AuthenticatedUser usuario) {
        expedientes.enviarAMesaDePartes(anticipoId, accion.comentario(), usuario);
        return detalle(anticipoId);
    }

    @PostMapping("/{anticipoId}/enviar-a-contabilidad")
    public Map<String, Object> aContabilidad(@PathVariable long anticipoId,
                                             @RequestBody Accion accion,
                                             @AuthenticationPrincipal AuthenticatedUser usuario) {
        expedientes.enviarAContabilidad(anticipoId, accion.comentario(), usuario);
        return detalle(anticipoId);
    }

    @PostMapping("/{anticipoId}/cerrar")
    public Map<String, Object> cerrar(@PathVariable long anticipoId,
                                      @RequestBody Accion accion,
                                      @AuthenticationPrincipal AuthenticatedUser usuario) {
        expedientes.cerrar(anticipoId, accion.comentario(), usuario);
        return detalle(anticipoId);
    }

    private static Role aRol(String bandeja) {
        return switch (bandeja == null ? "" : bandeja.toLowerCase(Locale.ROOT)) {
            case "costos" -> Role.COSTOS;
            case "mesa-partes" -> Role.MESA_PARTES;
            case "contabilidad" -> Role.CONTABILIDAD;
            default -> throw new ReglaNegocioException("Bandeja desconocida: " + bandeja);
        };
    }
}
