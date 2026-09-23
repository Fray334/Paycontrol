package com.dpworld.paycontrol.web;

import com.dpworld.paycontrol.security.AuthenticatedUser;
import com.dpworld.paycontrol.service.AvisoPendientesService;
import java.time.Instant;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Avisos de pendientes: lo que cada persona ve al entrar y, para administradores, el control de los
 * envios. Todo {@code /api/v1/admin/**} exige el rol ADMIN (SecurityConfig).
 */
@RestController
public class AvisoController {

    private final AvisoPendientesService avisos;
    private final JdbcClient jdbc;

    public AvisoController(AvisoPendientesService avisos, JdbcClient jdbc) {
        this.avisos = avisos;
        this.jdbc = jdbc;
    }

    @GetMapping("/api/v1/avisos/mios")
    public AvisoPendientesService.Mios mios(@AuthenticationPrincipal AuthenticatedUser usuario) {
        return avisos.misAvisos(usuario);
    }

    public record EnvioReciente(String destinatario, String tipo, String modo, int anticipos, Instant enviadoEn) {
    }

    public record Estado(AvisoPendientesService.Modo modo, String actualizadoPor, Instant actualizadoEn,
                         List<EnvioReciente> recientes) {
    }

    @GetMapping("/api/v1/admin/avisos")
    public Estado estado() {
        record Config(String por, Instant en) {
        }
        Config c = jdbc.sql("SELECT actualizado_por, actualizado_en FROM aviso_config WHERE clave = 'modo'")
                .query((rs, n) -> new Config(rs.getString("actualizado_por"),
                        rs.getTimestamp("actualizado_en").toInstant()))
                .optional().orElse(new Config(null, null));
        List<EnvioReciente> recientes = jdbc.sql("""
                        SELECT destinatario, tipo, modo, anticipos, enviado_en FROM aviso_enviado
                        ORDER BY enviado_en DESC LIMIT 20
                        """)
                .query((rs, n) -> new EnvioReciente(rs.getString("destinatario"), rs.getString("tipo"),
                        rs.getString("modo"), rs.getInt("anticipos"), rs.getTimestamp("enviado_en").toInstant()))
                .list();
        return new Estado(avisos.modo(), c.por(), c.en(), recientes);
    }

    /** Prueba: todo llega al administrador que la pide; a nadie mas. */
    @PostMapping("/api/v1/admin/avisos/prueba")
    public AvisoPendientesService.Resultado prueba(@RequestParam(defaultValue = "false") boolean completa,
                                                   @AuthenticationPrincipal AuthenticatedUser admin) {
        return avisos.enviarPrueba(admin, completa);
    }

    public record CambioModo(AvisoPendientesService.Modo modo) {
    }

    @PostMapping("/api/v1/admin/avisos/modo")
    public AvisoPendientesService.Resultado modo(@RequestBody CambioModo peticion,
                                                 @AuthenticationPrincipal AuthenticatedUser admin) {
        return avisos.cambiarModo(peticion.modo(), admin);
    }
}
