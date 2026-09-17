package com.dpworld.paycontrol.web;

import com.dpworld.paycontrol.repo.CatalogoRepository;
import com.dpworld.paycontrol.security.AuthenticatedUser;
import com.dpworld.paycontrol.service.AltaCatalogoService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Map;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Catalogos que alimentan el formulario.
 *
 * <p>Los desplegables se sirven paginados y filtrados desde el servidor. La Power App
 * cargaba las listas completas en memoria y chocaba con el limite de delegacion de 2 000
 * registros; aqui el problema no existe porque el filtrado ocurre en base de datos.
 */
@RestController
@RequestMapping("/api/v1/catalogos")
public class CatalogoController {

    private static final int LIMITE_MAXIMO = 100;

    private final CatalogoRepository catalogos;
    private final AltaCatalogoService altas;

    public CatalogoController(CatalogoRepository catalogos, AltaCatalogoService altas) {
        this.catalogos = catalogos;
        this.altas = altas;
    }

    public record NuevoBeneficiario(
            @NotBlank(message = "La razón social es obligatoria") @Size(max = 255) String razonSocial,
            @NotBlank(message = "El RUC es obligatorio")
            @Pattern(regexp = "\\d{11}", message = "El RUC debe tener 11 dígitos") String ruc) {
    }

    public record NuevoCliente(
            @NotBlank(message = "La razón social es obligatoria") @Size(max = 240) String razonSocial,
            @NotBlank(message = "El RUC es obligatorio")
            @Pattern(regexp = "\\d{11}", message = "El RUC debe tener 11 dígitos") String ruc) {
    }

    /**
     * Registra un beneficiario en LISTA DE CUENTAS BANCARIAS. Abierto a cualquier usuario
     * autenticado: la validacion de fondo la hacen Tesoreria y Contabilidad antes de pagar.
     */
    @PostMapping("/beneficiarios")
    public AltaCatalogoService.Alta agregarBeneficiario(@Valid @RequestBody NuevoBeneficiario peticion,
                                                        @AuthenticationPrincipal AuthenticatedUser usuario) {
        return altas.agregarBeneficiario(peticion.razonSocial(), peticion.ruc(), usuario);
    }

    @PostMapping("/clientes")
    public AltaCatalogoService.Alta agregarCliente(@Valid @RequestBody NuevoCliente peticion,
                                                   @AuthenticationPrincipal AuthenticatedUser usuario) {
        return altas.agregarCliente(peticion.razonSocial(), peticion.ruc(), usuario);
    }

    @GetMapping("/areas")
    public List<CatalogoRepository.AreaGeneral> areasGenerales() {
        return catalogos.areasGenerales();
    }

    /** Claves de aprobacion, que es la unidad con la que se configuran los aprobadores. */
    @GetMapping("/areas-aprobacion")
    public List<String> clavesDeAprobacion() {
        return catalogos.clavesDeAprobacion();
    }

    @GetMapping("/areas/{clave}/subareas")
    public List<CatalogoRepository.Area> subareas(@PathVariable String clave) {
        return catalogos.areasDe(clave);
    }

    @GetMapping("/areas/{clave}/conceptos")
    public List<CatalogoRepository.Concepto> conceptos(@PathVariable String clave) {
        return catalogos.conceptosDe(clave);
    }

    /**
     * Busqueda de beneficiarios con RUC y cuenta.
     *
     * <p>Devuelve el total ademas de la pagina para que la interfaz pueda indicar cuantos
     * resultados quedan fuera. Sin ese dato, un desplegable recortado parece un catalogo
     * incompleto y el usuario cree que faltan registros.
     *
     * <p>Los datos salen de PostgreSQL, no de SharePoint: la sincronizacion los mantiene al
     * dia. Por eso una busqueda mientras se escribe es barata y no depende de Graph.
     */
    @GetMapping("/beneficiarios")
    public CatalogoRepository.Resultado<CatalogoRepository.Beneficiario> beneficiarios(
            @RequestParam(defaultValue = "") String q,
            @RequestParam(defaultValue = "50") int limite) {
        int tamano = Math.min(Math.max(limite, 1), LIMITE_MAXIMO);
        return CatalogoRepository.Resultado.de(
                catalogos.beneficiarios(q, tamano), catalogos.contarBeneficiarios(q));
    }

    @GetMapping("/ejecutivos")
    public List<CatalogoRepository.Ejecutivo> ejecutivos(@RequestParam String areaClave) {
        return catalogos.ejecutivosDe(areaClave);
    }

    @GetMapping("/clientes")
    public CatalogoRepository.Resultado<String> clientes(
            @RequestParam(defaultValue = "") String q,
            @RequestParam(defaultValue = "50") int limite) {
        int tamano = Math.min(Math.max(limite, 1), LIMITE_MAXIMO);
        return CatalogoRepository.Resultado.de(
                catalogos.valoresDe("CLIENTE", q, tamano), catalogos.contarValores("CLIENTE", q));
    }

    @GetMapping("/lineas-budget")
    public CatalogoRepository.Resultado<String> lineasBudget(
            @RequestParam(defaultValue = "") String q,
            @RequestParam(defaultValue = "100") int limite) {
        int tamano = Math.min(Math.max(limite, 1), LIMITE_MAXIMO);
        return CatalogoRepository.Resultado.de(
                catalogos.valoresDe("LINEA_BUDGET", q, tamano),
                catalogos.contarValores("LINEA_BUDGET", q));
    }

    /** Valores fijos del formulario, servidos para no duplicarlos en el frontend. */
    @GetMapping("/opciones")
    public Map<String, List<String>> opciones() {
        return Map.of(
                "monedas", List.of("US$", "S/"),
                "tiposOperacion", List.of("Importación", "Exportación", "Marítimo", "Aéreo", "No aplica"),
                "asumeLogistics", List.of("Si", "No"),
                "sedes", com.dpworld.paycontrol.service.Sedes.OPCIONES);
    }
}
