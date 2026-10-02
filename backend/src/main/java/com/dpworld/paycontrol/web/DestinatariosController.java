package com.dpworld.paycontrol.web;

import com.dpworld.paycontrol.domain.Anticipo;
import com.dpworld.paycontrol.graph.DirectorioCorreoClient;
import com.dpworld.paycontrol.graph.GraphMailClient;
import com.dpworld.paycontrol.security.AuthenticatedUser;
import com.dpworld.paycontrol.service.CorreoService;
import com.dpworld.paycontrol.service.DestinatariosService;
import com.dpworld.paycontrol.service.ReglaNegocioException;
import com.dpworld.paycontrol.service.Sedes;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Sistema → Correos de registro (docs/specs/destinatarios-registro.md).
 *
 * <p>Fuera de {@code /api/v1/admin} a proposito: esa ruta solo admite administradores generales, y
 * aqui entran tambien los de area. Quien puede tocar que lo decide {@link DestinatariosService}.
 */
@RestController
@RequestMapping("/api/v1/destinatarios")
public class DestinatariosController {

    private static final Logger log = LoggerFactory.getLogger(DestinatariosController.class);

    private final DestinatariosService destinatarios;
    private final DirectorioCorreoClient directorio;
    private final CorreoService correo;
    private final GraphMailClient mail;

    public DestinatariosController(DestinatariosService destinatarios, DirectorioCorreoClient directorio,
                                   CorreoService correo, GraphMailClient mail) {
        this.destinatarios = destinatarios;
        this.directorio = directorio;
        this.correo = correo;
        this.mail = mail;
    }

    @GetMapping
    public Map<String, Object> configuracion(@AuthenticationPrincipal AuthenticatedUser usuario) {
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("areas", destinatarios.listar(usuario));
        r.put("modo", destinatarios.modo().name());
        r.put("puedeCambiarModo", usuario.isAdmin());
        r.put("sedes", Sedes.OPCIONES);
        try {
            r.put("buzonPrueba", mail.buzonQueEnvia());
        } catch (Exception e) {
            log.warn("No se pudo saber el buzon que envia: {}", e.getMessage());
        }
        return r;
    }

    @GetMapping("/directorio")
    public List<DirectorioCorreoClient.Entrada> buscar(@RequestParam("q") String texto,
                                                       @AuthenticationPrincipal AuthenticatedUser usuario) {
        destinatarios.exigirAlgunaArea(usuario);
        return directorio.buscar(texto);
    }

    @PostMapping
    public DestinatariosService.Destinatario agregar(@RequestBody DestinatariosService.Nuevo nuevo,
                                                     @AuthenticationPrincipal AuthenticatedUser usuario) {
        return destinatarios.agregar(nuevo, usuario);
    }

    @PostMapping("/{id}/quitar")
    public Map<String, Object> quitar(@PathVariable long id, @AuthenticationPrincipal AuthenticatedUser usuario) {
        destinatarios.quitar(id, usuario);
        return Map.of("quitado", true);
    }

    public record CambioModo(String modo) {
    }

    @PostMapping("/modo")
    public Map<String, Object> modo(@RequestBody CambioModo cuerpo, @AuthenticationPrincipal AuthenticatedUser usuario) {
        DestinatariosService.Modo nuevo;
        try {
            nuevo = DestinatariosService.Modo.valueOf(cuerpo.modo() == null ? "" : cuerpo.modo());
        } catch (IllegalArgumentException e) {
            throw new ReglaNegocioException("El modo es ACTIVO o PRUEBA");
        }
        destinatarios.cambiarModo(nuevo, usuario);
        return Map.of("modo", nuevo.name());
    }

    @PostMapping("/comprobar")
    public Map<String, Object> comprobar(@AuthenticationPrincipal AuthenticatedUser usuario) {
        return Map.of("noEncontrados", destinatarios.comprobar(usuario));
    }

    public record Ejemplo(String areaGeneral, Long areaId, String sede) {
    }

    /**
     * Manda al buzon que envia un aviso de muestra de esa area y sede, con la franja de a quien le
     * llegaria. Quien registra es quien pulsa; el ejecutivo y la agencia dependen de cada anticipo.
     */
    @PostMapping("/ejemplo")
    public Map<String, Object> ejemplo(@RequestBody Ejemplo cuerpo, @AuthenticationPrincipal AuthenticatedUser usuario) {
        DestinatariosService.AreaGeneral general = destinatarios.listar(usuario).stream()
                .filter(g -> g.clave().equals(cuerpo.areaGeneral())).findFirst()
                .orElseThrow(() -> new ReglaNegocioException("No tiene acceso a esa área"));
        String area = cuerpo.areaId() == null ? general.etiqueta() : general.areas().stream()
                .filter(a -> a.id() == cuerpo.areaId()).findFirst()
                .orElseThrow(() -> new ReglaNegocioException("No tiene acceso a esa área")).etiqueta();

        Anticipo a = new Anticipo();
        a.setCodigoAnticipo("EJEMPLO");
        a.setRazonSocial("BENEFICIARIO DE EJEMPLO S.A.C.");
        a.setRucBeneficiario("20000000001");
        a.setMoneda("US$");
        a.setImporte(new BigDecimal("1234.56"));
        a.setFecha(Instant.now());
        a.setSolicitante("Ejecutivo de ejemplo");
        a.setEmailUsuario(usuario.email());
        a.setAreaGeneral(general.etiqueta());
        a.setArea(area);
        a.setSede(cuerpo.sede() == null || cuerpo.sede().isBlank() ? "CLL" : cuerpo.sede());
        a.setConcepto("Concepto de ejemplo");
        a.setReferenciaBl("MEDU0000000");

        String buzon = correo.enviarRegistroDePrueba(a, correo.repartoDeRegistro(a, List.of()));
        return Map.of("enviadoA", buzon);
    }
}
