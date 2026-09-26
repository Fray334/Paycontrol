package com.dpworld.paycontrol.web;

import com.dpworld.paycontrol.security.AuthenticatedUser;
import com.dpworld.paycontrol.service.GestionAnticipoService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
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
 * Anular y reasignar un anticipo. El permiso —administrador general o del area del anticipo— lo
 * comprueba el servicio con el anticipo en la mano: depende de su area, no solo del rol.
 */
@RestController
@RequestMapping("/api/v1/anticipos/{anticipoId}")
@Validated
public class GestionAnticipoController {

    private final GestionAnticipoService gestion;

    public GestionAnticipoController(GestionAnticipoService gestion) {
        this.gestion = gestion;
    }

    public record AnularRequest(@NotBlank @Size(max = 500) String motivo) {
    }

    public record ReasignarRequest(@NotBlank @Size(max = 200) String solicitante,
                                   @NotBlank @Size(max = 500) String motivo) {
    }

    @GetMapping("/gestion")
    public GestionAnticipoService.Opciones opciones(@PathVariable long anticipoId,
                                                    @AuthenticationPrincipal AuthenticatedUser usuario) {
        return gestion.opciones(anticipoId, usuario);
    }

    @PostMapping("/anular")
    public Map<String, Object> anular(@PathVariable long anticipoId, @Valid @RequestBody AnularRequest peticion,
                                      @AuthenticationPrincipal AuthenticatedUser usuario) {
        gestion.anular(anticipoId, peticion.motivo(), usuario);
        return Map.of("segundosParaDeshacer", gestion.segundosParaDeshacer(anticipoId));
    }

    @PostMapping("/anular/deshacer")
    public Map<String, Object> deshacer(@PathVariable long anticipoId,
                                        @AuthenticationPrincipal AuthenticatedUser usuario) {
        gestion.deshacerAnulacion(anticipoId, usuario);
        return Map.of("deshecho", true);
    }

    @PostMapping("/reasignar")
    public Map<String, Object> reasignar(@PathVariable long anticipoId, @Valid @RequestBody ReasignarRequest peticion,
                                         @AuthenticationPrincipal AuthenticatedUser usuario) {
        gestion.reasignar(anticipoId, peticion.solicitante(), peticion.motivo(), usuario);
        return Map.of("solicitante", peticion.solicitante().trim());
    }
}
