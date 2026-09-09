package com.dpworld.paycontrol.web;

import com.dpworld.paycontrol.domain.Apelacion;
import com.dpworld.paycontrol.domain.Justificacion;
import com.dpworld.paycontrol.security.AuthenticatedUser;
import com.dpworld.paycontrol.service.RendicionService;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Justificaciones y apelaciones desde el lado del solicitante. */
@RestController
@RequestMapping("/api/v1")
@Validated
public class RendicionController {

    private final RendicionService rendicion;

    public RendicionController(RendicionService rendicion) {
        this.rendicion = rendicion;
    }

    public record TextoRequest(
            @NotBlank(message = "Debe explicar el motivo")
            @Size(min = 20, max = 2000, message = "El texto debe tener entre 20 y 2000 caracteres")
            String texto) {
    }

    @PostMapping("/anticipos/{anticipoId}/justificacion")
    public ResponseEntity<Justificacion> justificar(@PathVariable long anticipoId,
                                                    @RequestBody TextoRequest peticion,
                                                    @AuthenticationPrincipal AuthenticatedUser usuario) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(rendicion.justificar(anticipoId, peticion.texto(), usuario));
    }

    @GetMapping("/anticipos/{anticipoId}/justificacion")
    public List<Justificacion> justificaciones(@PathVariable long anticipoId) {
        return rendicion.misJustificaciones(anticipoId);
    }

    @PostMapping("/apelaciones")
    public ResponseEntity<Apelacion> apelar(@RequestBody TextoRequest peticion,
                                            @AuthenticationPrincipal AuthenticatedUser usuario) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(rendicion.apelar(peticion.texto(), usuario));
    }

    @GetMapping("/apelaciones")
    public List<Apelacion> misApelaciones(@AuthenticationPrincipal AuthenticatedUser usuario) {
        return rendicion.misApelaciones(usuario);
    }
}
