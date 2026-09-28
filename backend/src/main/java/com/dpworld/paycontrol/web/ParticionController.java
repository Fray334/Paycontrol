package com.dpworld.paycontrol.web;

import com.dpworld.paycontrol.security.AuthenticatedUser;
import com.dpworld.paycontrol.security.ClientIp;
import com.dpworld.paycontrol.security.TurnstileVerifier;
import com.dpworld.paycontrol.service.CierreSaldoService;
import com.dpworld.paycontrol.service.ParticionService;
import com.dpworld.paycontrol.service.ReglaNegocioException;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.Map;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/** Rendido parcial (fase 6): cerrar un saldo sin factura y la trazabilidad de las particiones. */
@RestController
public class ParticionController {

    private final CierreSaldoService cierres;
    private final ParticionService particiones;
    private final TurnstileVerifier turnstile;

    public ParticionController(CierreSaldoService cierres, ParticionService particiones, TurnstileVerifier turnstile) {
        this.cierres = cierres;
        this.particiones = particiones;
        this.turnstile = turnstile;
    }

    @PostMapping(value = "/api/v1/anticipos/{anticipoId}/cerrar-saldo", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public Map<String, Object> cerrarSaldo(@PathVariable long anticipoId,
                                           @RequestParam("motivo") String motivo,
                                           @RequestParam(value = "devolucion", defaultValue = "false") boolean devolucion,
                                           @RequestParam(value = "archivo", required = false) MultipartFile archivo,
                                           @RequestHeader(value = "X-Turnstile-Token", required = false) String token,
                                           @AuthenticationPrincipal AuthenticatedUser usuario,
                                           HttpServletRequest request) {
        turnstile.exigir(token, ClientIp.of(request));
        cierres.cerrar(anticipoId, motivo, devolucion, archivo, usuario);
        return Map.of("estado", "Aplicado");
    }

    /** Para la bandeja de Costos: los saldos que puede cerrar sin factura. */
    @GetMapping("/api/v1/saldos-abiertos")
    public List<ParticionService.SaldoAbierto> saldosAbiertos(@AuthenticationPrincipal AuthenticatedUser usuario) {
        if (!usuario.isAdmin() && !usuario.tieneRol(AuthenticatedUser.Role.COSTOS)) {
            throw new ReglaNegocioException("Solo Costos y los administradores ven los saldos abiertos");
        }
        return particiones.saldosAbiertos();
    }

    @GetMapping("/api/v1/admin/particiones")
    public List<ParticionService.Particion> listar(@AuthenticationPrincipal AuthenticatedUser usuario) {
        exigirAdmin(usuario);
        return particiones.listar();
    }

    @PostMapping("/api/v1/admin/particiones/{id}/reintentar")
    public Map<String, Object> reintentar(@PathVariable long id, @AuthenticationPrincipal AuthenticatedUser usuario) {
        exigirAdmin(usuario);
        particiones.reintentar(id, usuario);
        return Map.of("reintentado", true);
    }

    private static void exigirAdmin(AuthenticatedUser usuario) {
        if (!usuario.isAdmin()) {
            throw new ReglaNegocioException("Solo el administrador general ve las particiones");
        }
    }
}
