package com.dpworld.paycontrol.web;

import com.dpworld.paycontrol.security.AuthenticatedUser;
import com.dpworld.paycontrol.service.TableroService;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Tablero de pendientes por rendir.
 *
 * <p>Lo abren quienes tienen el rol TABLERO, los administradores generales y los administradores
 * de area —estos ultimos ven solo la suya—. El filtro por area no es un parametro de la peticion
 * a proposito: si lo fuera, cualquiera con el rol podria pedir el area que no le toca.
 */
@RestController
@RequestMapping("/api/v1/tablero")
@PreAuthorize("hasAnyRole('TABLERO', 'ADMIN') or @identidadService.administraAlgunArea(authentication.name)")
public class TableroController {

    private final TableroService tablero;

    public TableroController(TableroService tablero) {
        this.tablero = tablero;
    }

    @GetMapping("/pendientes")
    public TableroService.Tablero pendientes(
            @RequestParam(defaultValue = "EJECUTIVO") TableroService.Agrupacion agrupacion,
            @RequestParam(defaultValue = "TODO") TableroService.Ambito ambito,
            @AuthenticationPrincipal AuthenticatedUser usuario) {
        return tablero.pendientes(agrupacion, ambito, usuario);
    }
}
