package com.dpworld.paycontrol.web;

import com.dpworld.paycontrol.security.AuthenticatedUser;
import com.dpworld.paycontrol.service.SituacionService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Size;
import java.util.Map;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Confirmacion de pago de un anticipo sin constancia en SharePoint. */
@RestController
@RequestMapping("/api/v1/anticipos/{anticipoId}")
@Validated
public class SituacionController {

    private final SituacionService situaciones;

    public SituacionController(SituacionService situaciones) {
        this.situaciones = situaciones;
    }

    public record ConfirmacionRequest(@Size(max = 500) String nota) {
    }

    @PostMapping("/confirmar-pago")
    public Map<String, String> confirmarPago(@PathVariable long anticipoId,
                                             @Valid @RequestBody(required = false) ConfirmacionRequest peticion,
                                             @AuthenticationPrincipal AuthenticatedUser usuario) {
        String situacion = situaciones.confirmarPago(anticipoId, usuario, peticion == null ? null : peticion.nota());
        return Map.of("situacion", situacion);
    }
}
