package com.dpworld.paycontrol.web;

import com.dpworld.paycontrol.security.AuthenticatedUser;
import com.dpworld.paycontrol.service.HistorialService;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Historial de anticipos.
 *
 * <p>Un unico endpoint sirve a los dos casos. El parametro {@code global} solo surte efecto
 * si quien pregunta tiene rol de administrador; para el resto se ignora en silencio y la
 * consulta queda acotada a sus propios registros. La respuesta indica en
 * {@code alcanceGlobal} que alcance se aplico realmente, para que la interfaz no muestre un
 * conmutador que no hace nada.
 */
@RestController
@RequestMapping("/api/v1/historial")
public class HistorialController {

    private final HistorialService historial;
    private final com.dpworld.paycontrol.service.IdentidadService identidad;

    public HistorialController(HistorialService historial,
                               com.dpworld.paycontrol.service.IdentidadService identidad) {
        this.historial = historial;
        this.identidad = identidad;
    }

    @GetMapping
    public HistorialService.Pagina buscar(
            @RequestParam(required = false) String q,
            @RequestParam(required = false) String razonSocial,
            @RequestParam(required = false) String solicitante,
            @RequestParam(required = false) String tipoOperacion,
            @RequestParam(required = false) String sede,
            @RequestParam(required = false) String areaGeneral,
            @RequestParam(required = false) String area,
            @RequestParam(required = false) String estado,
            @RequestParam(required = false)
            @jakarta.validation.constraints.Pattern(regexp = "[A-Z_]{0,30}") String situacion,
            @RequestParam(required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant fechaDesde,
            @RequestParam(required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant fechaHasta,
            @RequestParam(required = false, defaultValue = "fecha") String ordenarPor,
            @RequestParam(required = false, defaultValue = "desc") String direccion,
            @RequestParam(required = false, defaultValue = "0") Integer pagina,
            @RequestParam(required = false, defaultValue = "25") Integer tamano,
            @RequestParam(required = false, defaultValue = "false") boolean global,
            @AuthenticationPrincipal AuthenticatedUser usuario) {

        HistorialService.Filtros filtros = new HistorialService.Filtros(
                q, razonSocial, solicitante, tipoOperacion, sede, areaGeneral, area, estado,
                situacion, fechaDesde, fechaHasta, ordenarPor, direccion, pagina, tamano);

        return historial.buscar(filtros, usuario, global);
    }

    @GetMapping("/opciones")
    public Map<String, List<String>> opciones(
            @RequestParam(required = false, defaultValue = "false") boolean global,
            @AuthenticationPrincipal AuthenticatedUser usuario) {
        return historial.opcionesDeFiltro(usuario, global);
    }

    /**
     * Lo que la interfaz necesita para decidir qué ofrecer: el conmutador de historial general y
     * los módulos del menú. Las áreas administradas viajan aquí porque dan acceso al tablero sin
     * necesidad de un rol explícito; el backend vuelve a comprobarlo en cada petición.
     */
    @GetMapping("/perfil")
    public Map<String, Object> perfil(@AuthenticationPrincipal AuthenticatedUser usuario) {
        return Map.of(
                "email", usuario.email(),
                "nombre", usuario.displayName(),
                "esAdmin", usuario.isAdmin(),
                "roles", usuario.authorityNames(),
                "areasAdministradas", identidad.areasAdministradas(usuario.email()));
    }
}
