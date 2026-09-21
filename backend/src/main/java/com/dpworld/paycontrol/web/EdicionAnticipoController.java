package com.dpworld.paycontrol.web;

import com.dpworld.paycontrol.security.AuthenticatedUser;
import com.dpworld.paycontrol.service.EdicionAnticipoService;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Set;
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
 * <p>La lista de campos corregibles la publica el servidor ({@code GET .../edicion}) y es la misma
 * que aplica al guardar: la interfaz pinta con ella, en vez de llevar su propia copia que pueda
 * quedarse desfasada.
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
            @Size(max = 60) String tipoOperacion,
            @Size(max = 500) String referenciaBl,
            @Size(max = 500) String referenciaBk,
            @Size(max = 300) String cliente,
            @Size(max = 10) String sede,
            @Size(max = 10) String asumeLogistics,
            @Size(max = 1000) String comentario) {
    }

    public record RespuestaRequest(@Size(min = 10, max = 1000) String comentario) {
    }

    public record CamposEditables(List<String> editables, Set<String> bloqueados) {
    }

    @GetMapping("/edicion")
    public CamposEditables campos() {
        return new CamposEditables(
                EdicionAnticipoService.camposEditables(),
                EdicionAnticipoService.camposBloqueados());
    }

    @PostMapping("/edicion")
    public EdicionAnticipoService.Resultado editar(@PathVariable long anticipoId,
                                                   @RequestBody CambiosRequest peticion,
                                                   @AuthenticationPrincipal AuthenticatedUser usuario) {
        return edicion.editar(anticipoId, new EdicionAnticipoService.Cambios(
                peticion.concepto(), peticion.tipoOperacion(), peticion.referenciaBl(),
                peticion.referenciaBk(), peticion.cliente(), peticion.sede(),
                peticion.asumeLogistics(), peticion.comentario()), usuario);
    }

    /** Responder a la observacion sin adjuntar una factura nueva. */
    @PostMapping("/responder")
    public EdicionAnticipoService.Resultado responder(@PathVariable long anticipoId,
                                                      @RequestBody RespuestaRequest peticion,
                                                      @AuthenticationPrincipal AuthenticatedUser usuario) {
        return edicion.responder(anticipoId, peticion.comentario(), usuario);
    }
}
