package com.dpworld.paycontrol.web;

import com.dpworld.paycontrol.security.AuthenticatedUser;
import com.dpworld.paycontrol.service.EdicionAnticipoService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Size;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Correccion y respuesta de un anticipo devuelto por Costos.
 *
 * <p>Las opciones validas las publica el servidor ({@code GET .../edicion}) y son las mismas que
 * aplica al guardar: dependen del area del anticipo, y la interfaz las pinta tal cual en vez de
 * llevar su propia copia que pueda quedarse desfasada.
 */
@RestController
@RequestMapping("/api/v1/anticipos/{anticipoId}")
@Validated
public class EdicionAnticipoController {

    private final EdicionAnticipoService edicion;

    public EdicionAnticipoController(EdicionAnticipoService edicion) {
        this.edicion = edicion;
    }

    public record CambiosRequest(
            @Size(max = 200) String concepto,
            @Size(max = 200) String conceptoPersonalizado,
            @Size(max = 60) String tipoOperacion,
            @Size(max = 500) String referenciaBl,
            @Size(max = 500) String referenciaBk,
            @Size(max = 300) String cliente,
            @Size(max = 10) String sede,
            @Size(max = 1000) String comentario) {
    }

    public record RespuestaRequest(@Size(min = 10, max = 1000) String comentario) {
    }

    @GetMapping("/edicion")
    public EdicionAnticipoService.Opciones opciones(@PathVariable long anticipoId,
                                                    @AuthenticationPrincipal AuthenticatedUser usuario) {
        return edicion.opciones(anticipoId, usuario);
    }

    @PostMapping("/edicion")
    public EdicionAnticipoService.Resultado editar(@PathVariable long anticipoId,
                                                   @Valid @RequestBody CambiosRequest peticion,
                                                   @AuthenticationPrincipal AuthenticatedUser usuario) {
        return edicion.editar(anticipoId, new EdicionAnticipoService.Cambios(
                peticion.concepto(), peticion.conceptoPersonalizado(), peticion.tipoOperacion(),
                peticion.referenciaBl(), peticion.referenciaBk(), peticion.cliente(), peticion.sede(),
                peticion.comentario()), usuario);
    }

    /** Responder a la observacion sin adjuntar una factura nueva. */
    @PostMapping("/responder")
    public EdicionAnticipoService.Resultado responder(@PathVariable long anticipoId,
                                                      @Valid @RequestBody RespuestaRequest peticion,
                                                      @AuthenticationPrincipal AuthenticatedUser usuario) {
        return edicion.responder(anticipoId, peticion.comentario(), usuario);
    }
}
