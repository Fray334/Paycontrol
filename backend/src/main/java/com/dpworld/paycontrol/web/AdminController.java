package com.dpworld.paycontrol.web;

import com.dpworld.paycontrol.domain.Apelacion;
import com.dpworld.paycontrol.domain.AuditLog;
import com.dpworld.paycontrol.domain.Bloqueo;
import com.dpworld.paycontrol.domain.Justificacion;
import com.dpworld.paycontrol.graph.GraphUsersClient;
import com.dpworld.paycontrol.repo.AuditLogRepository;
import com.dpworld.paycontrol.repo.BloqueoRepository;
import com.dpworld.paycontrol.repo.MsCredentialRepository;
import com.dpworld.paycontrol.security.AuditService;
import com.dpworld.paycontrol.security.AuthenticatedUser;
import com.dpworld.paycontrol.service.AprobadorReglaService;
import com.dpworld.paycontrol.service.BuscadorIntegral;
import com.dpworld.paycontrol.service.IdentidadService;
import com.dpworld.paycontrol.service.RebusquedaIntegralService;
import com.dpworld.paycontrol.service.RendicionService;
import com.dpworld.paycontrol.service.SincronizacionService;
import com.dpworld.paycontrol.service.SpUserService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Operaciones de administracion.
 *
 * <p>Todo lo que cuelga de {@code /api/v1/admin/**} exige el rol ADMIN, impuesto en
 * {@link com.dpworld.paycontrol.config.SecurityConfig}. El rol proviene de la lista
 * configurada en {@code paycontrol.rules.admin-emails}, no de un campo enviado por el
 * cliente ni de una comparacion de correos escrita en el codigo como hacia la Power App.
 */
@RestController
@RequestMapping("/api/v1/admin")
@Validated
public class AdminController {

    private final RendicionService rendicion;
    private final BloqueoRepository bloqueos;
    private final AuditLogRepository auditoria;
    private final SincronizacionService sincronizacion;
    private final GraphUsersClient directorio;
    private final SpUserService spUsers;
    private final AprobadorReglaService aprobadorReglas;
    private final IdentidadService identidad;
    private final AuditService audit;
    private final MsCredentialRepository credencialesRepo;
    private final RebusquedaIntegralService rebusqueda;
    private final BuscadorIntegral buscadorIntegral;

    public AdminController(RebusquedaIntegralService rebusqueda,
                           BuscadorIntegral buscadorIntegral,
                           RendicionService rendicion,
                           BloqueoRepository bloqueos,
                           AuditLogRepository auditoria,
                           SincronizacionService sincronizacion,
                           GraphUsersClient directorio,
                           SpUserService spUsers,
                           AprobadorReglaService aprobadorReglas,
                           IdentidadService identidad,
                           AuditService audit,
                           MsCredentialRepository credencialesRepo) {
        this.rebusqueda = rebusqueda;
        this.buscadorIntegral = buscadorIntegral;
        this.credencialesRepo = credencialesRepo;
        this.identidad = identidad;
        this.audit = audit;
        this.rendicion = rendicion;
        this.bloqueos = bloqueos;
        this.auditoria = auditoria;
        this.sincronizacion = sincronizacion;
        this.directorio = directorio;
        this.spUsers = spUsers;
        this.aprobadorReglas = aprobadorReglas;
    }

    public record ResolucionRequest(boolean aceptar, @Size(max = 1000) String comentario) {
    }

    public record BloqueoRequest(
            @NotBlank @Email String email,
            @Size(max = 500) String motivo) {
    }

    // --- Justificaciones -------------------------------------------------------------

    @GetMapping("/justificaciones")
    public Page<Justificacion> justificaciones(@RequestParam(defaultValue = "0") int pagina,
                                               @RequestParam(defaultValue = "25") int tamano) {
        return rendicion.justificacionesPendientes(pagina, tamano);
    }

    @PostMapping("/justificaciones/{id}")
    public Justificacion resolverJustificacion(@PathVariable long id,
                                               @RequestBody ResolucionRequest peticion,
                                               @AuthenticationPrincipal AuthenticatedUser admin) {
        return rendicion.resolverJustificacion(id, peticion.aceptar(), peticion.comentario(), admin);
    }

    // --- Apelaciones -----------------------------------------------------------------

    @GetMapping("/apelaciones")
    public Page<Apelacion> apelaciones(@RequestParam(defaultValue = "0") int pagina,
                                       @RequestParam(defaultValue = "25") int tamano) {
        return rendicion.apelacionesPendientes(pagina, tamano);
    }

    @PostMapping("/apelaciones/{id}")
    public Apelacion resolverApelacion(@PathVariable long id,
                                       @RequestBody ResolucionRequest peticion,
                                       @AuthenticationPrincipal AuthenticatedUser admin) {
        return rendicion.resolverApelacion(id, peticion.aceptar(), peticion.comentario(), admin);
    }

    // --- Bloqueos --------------------------------------------------------------------

    @GetMapping("/bloqueos")
    public Page<Bloqueo> bloqueosActivos(@RequestParam(defaultValue = "0") int pagina,
                                         @RequestParam(defaultValue = "25") int tamano) {
        return bloqueos.findByActivoTrueOrderByCreadoEnDesc(
                PageRequest.of(pagina, Math.min(tamano, 100)));
    }

    @PostMapping("/bloqueos")
    public Bloqueo bloquear(@RequestBody BloqueoRequest peticion,
                            @AuthenticationPrincipal AuthenticatedUser admin) {
        return rendicion.bloquearManualmente(peticion.email(), peticion.motivo(), admin);
    }

    // --- Sincronizacion con SharePoint -----------------------------------------------

    /**
     * Ejecuta una sincronizacion bajo demanda.
     *
     * <p>Orden recomendado la primera vez: {@code usuarios} para poblar la correspondencia
     * entre identificadores y correos, {@code ejecutivos} para completar los correos que el
     * CSV no traia, y {@code backfill} para reemplazar el historico importado con los datos
     * fieles de Graph. A partir de ahi la tarea programada mantiene el espejo al dia.
     *
     * @param operacion usuarios | ejecutivos | backfill | incremental
     */
    @PostMapping("/sincronizacion/{operacion}")
    public SincronizacionService.Resultado sincronizar(@PathVariable String operacion,
                                                       @AuthenticationPrincipal AuthenticatedUser admin) {
        return switch (operacion) {
            case "usuarios" -> sincronizacion.sincronizarUsuarios();
            case "ejecutivos" -> sincronizacion.sincronizarEjecutivos();
            case "backfill" -> sincronizacion.backfillAnticipos();
            case "incremental" -> sincronizacion.sincronizarIncremental();
            default -> throw new com.dpworld.paycontrol.service.ReglaNegocioException(
                    "Operación no reconocida. Use: usuarios, ejecutivos, backfill o incremental");
        };
    }

    // --- Integrales faltantes --------------------------------------------------------

    /** Cuantos anticipos siguen sin Integral y como va la ultima pasada. */
    @GetMapping("/integral/rebusqueda")
    public RebusquedaIntegralService.Estado estadoRebusqueda() {
        return rebusqueda.estado();
    }

    /** Arranca la pasada en segundo plano y responde de inmediato; se sigue con el GET. */
    @PostMapping("/integral/rebusqueda")
    public RebusquedaIntegralService.Estado iniciarRebusqueda(@AuthenticationPrincipal AuthenticatedUser admin) {
        return rebusqueda.iniciar(admin);
    }

    @PostMapping("/integral/rebusqueda/cancelar")
    public RebusquedaIntegralService.Estado cancelarRebusqueda() {
        return rebusqueda.cancelar();
    }

    /** Solo lectura: muestra como se separan unas referencias y que Integrales tendrian. */
    @GetMapping("/integral/probar")
    public BuscadorIntegral.Prueba probarIntegral(
            @RequestParam(defaultValue = "") @Size(max = 1000) String bl,
            @RequestParam(defaultValue = "") @Size(max = 1000) String bk,
            @RequestParam(defaultValue = "false") boolean exportacion) {
        return buscadorIntegral.probar(bl, bk, exportacion);
    }

    // --- Aprobadores fijos por area ---------------------------------------------------

    @GetMapping("/aprobadores")
    public List<AprobadorReglaService.Regla> aprobadores() {
        return aprobadorReglas.listar();
    }

    @PostMapping("/aprobadores")
    public AprobadorReglaService.Regla crearAprobador(
            @RequestBody AprobadorReglaService.Peticion peticion) {
        return aprobadorReglas.crear(peticion);
    }

    @PostMapping("/aprobadores/{id}")
    public AprobadorReglaService.Regla actualizarAprobador(
            @PathVariable long id, @RequestBody AprobadorReglaService.Peticion peticion) {
        return aprobadorReglas.actualizar(id, peticion);
    }

    public record ReemplazoRequest(@NotBlank @Email String email) {
    }

    /** Cambia quien ocupa la posicion, conservando area, tramo y jerarquia. */
    @PostMapping("/aprobadores/{id}/reemplazar")
    public AprobadorReglaService.Regla reemplazarAprobador(@PathVariable long id,
                                                          @RequestBody ReemplazoRequest peticion) {
        return aprobadorReglas.reemplazar(id, peticion.email());
    }

    /**
     * @param direccion {@code subir} acerca al aprobador al final de la cadena, que es la
     *                  posicion de mayor jerarquia
     */
    @PostMapping("/aprobadores/{id}/mover")
    public List<AprobadorReglaService.Regla> moverAprobador(@PathVariable long id,
                                                           @RequestParam String direccion) {
        return aprobadorReglas.mover(id, "subir".equalsIgnoreCase(direccion));
    }

    @DeleteMapping("/aprobadores/{id}")
    public Map<String, Object> eliminarAprobador(@PathVariable long id) {
        aprobadorReglas.eliminar(id);
        return Map.of("eliminado", id);
    }

    /**
     * Resuelve en SharePoint los aprobadores que aun no tienen identificador y devuelve los
     * que siguen sin poder resolverse, que son los que no llegarian a la cadena.
     */
    @PostMapping("/aprobadores/verificar")
    public Map<String, Object> verificarAprobadores() {
        List<AprobadorReglaService.Regla> irresolubles = aprobadorReglas.verificar();
        return Map.of(
                "correcto", irresolubles.isEmpty(),
                "sinResolver", irresolubles);
    }

    // --- Estado de la sincronizacion ---------------------------------------------------

    @GetMapping("/sincronizacion/estado")
    public List<Map<String, Object>> estadoSincronizacion() {
        return sincronizacion.estado();
    }

    // --- Directorio de personas -------------------------------------------------------

    /**
     * Busca personas en el directorio de Entra ID, dentro de la empresa configurada.
     *
     * <p>Es de solo lectura y no toca SharePoint: sirve para elegir a quien se quiere,
     * viendo su puesto y si la cuenta sigue activa. El identificador que hace falta para
     * escribir en una columna de persona se obtiene despues, con {@link #lookupId}.
     */
    @GetMapping("/usuarios/buscar")
    public List<GraphUsersClient.UsuarioDirectorio> buscarUsuarios(
            @RequestParam @Size(min = 2, max = 60) String nombre) {
        return directorio.buscarPorNombre(nombre);
    }

    /**
     * @param correo direccion de la persona, tal como la devuelve la busqueda
     * @return el LookupId de la lista de anticipos, creando el usuario en el sitio si aun no
     *         figuraba en el
     */
    @GetMapping("/usuarios/lookup")
    public Map<String, Object> lookupId(@RequestParam @NotBlank @Email String correo) {
        Optional<Integer> id = spUsers.lookupId(correo);
        return Map.of(
                "correo", correo.trim().toLowerCase(java.util.Locale.ROOT),
                "sitio", "ANTICIPOS",
                "lookupId", id.map(Object.class::cast).orElse("no resuelto"),
                "resuelto", id.isPresent());
    }

    /**
     * Salud de las credenciales de Microsoft, sin exponer ningun secreto.
     *
     * <p>Un refresh token revocado no rompe la aplicacion: solo deja de funcionar lo que depende
     * de esa audiencia. La sincronizacion de anticipos puede seguir viva mientras la busqueda de
     * personas lleva dias caida, y nadie se entera hasta que alguien la usa. Aqui se ve.
     */
    @GetMapping("/credenciales")
    public List<Map<String, Object>> credenciales() {
        return credencialesRepo.findAll().stream()
                .map(c -> {
                    Map<String, Object> fila = new java.util.LinkedHashMap<>();
                    fila.put("audiencia", c.getAudiencia());
                    fila.put("actualizadoEn", c.getActualizadoEn());
                    fila.put("correcta", c.getUltimoError() == null);
                    // Nunca el token: solo si existe y cuando fallo.
                    fila.put("tieneToken", c.getRefreshToken() != null && !c.getRefreshToken().isBlank());
                    fila.put("ultimoError", c.getUltimoError());
                    fila.put("ultimoErrorEn", c.getUltimoErrorEn());
                    fila.put("requiereReautorizacion",
                            c.getUltimoError() != null && c.getUltimoError().contains("invalid_grant"));
                    return fila;
                })
                .toList();
    }

    // --- Identidad: alias de correo y administradores de area --------------------------

    /**
     * Alias que relacionan el correo de inicio de sesion con el de las columnas de persona.
     *
     * <p>Sin alias verificado, un ejecutivo no puede rendir los anticipos pedidos a su nombre.
     * Los que llegan con {@code verificado = false} son conjeturas del patron de correo y no
     * conceden nada: hay que confirmarlos aqui.
     */
    @GetMapping("/identidad/alias")
    public Map<String, Object> alias(@RequestParam(defaultValue = "false") boolean soloPendientes) {
        return Map.of(
                "alias", identidad.listarAlias(soloPendientes),
                "ejecutivosSinAlias", identidad.ejecutivosSinAlias());
    }

    public record FijarAlias(@NotBlank @Email String emailLogin,
                             @NotBlank @Email String emailClaims,
                             String nombre,
                             String nota) {
    }

    @PostMapping("/identidad/alias")
    public Map<String, Object> fijarAlias(@Valid @RequestBody FijarAlias req,
                                          @AuthenticationPrincipal AuthenticatedUser usuario) {
        identidad.fijarAlias(req.emailLogin(), req.emailClaims(), req.nombre(), req.nota());
        audit.ok(usuario.email(), "ALIAS_FIJADO", "identidad/" + req.emailLogin(),
                Map.of("claims", req.emailClaims()));
        return Map.of("guardado", true);
    }

    @DeleteMapping("/identidad/alias")
    public Map<String, Object> borrarAlias(@RequestParam @NotBlank @Email String emailLogin,
                                           @AuthenticationPrincipal AuthenticatedUser usuario) {
        identidad.eliminarAlias(emailLogin);
        audit.ok(usuario.email(), "ALIAS_ELIMINADO", "identidad/" + emailLogin, Map.of());
        return Map.of("eliminado", true);
    }

    /** Fuerza una nueva resolucion sin esperar a la sincronizacion nocturna. */
    @PostMapping("/identidad/resolver")
    public IdentidadService.ResultadoResolucion resolverAlias(
            @AuthenticationPrincipal AuthenticatedUser usuario) {
        IdentidadService.ResultadoResolucion resultado = identidad.resolverAlias();
        audit.ok(usuario.email(), "ALIAS_RESUELTOS", null,
                Map.of("graph", resultado.porGraph(), "historico", resultado.porHistorico()));
        return resultado;
    }

    /**
     * Administradores generales. Los marcados {@code deArranque} vienen de {@code ADMIN_EMAILS}
     * y no se pueden revocar desde aqui: son la via de recuperacion.
     */
    @GetMapping("/identidad/admins-generales")
    public List<IdentidadService.AdminGeneral> adminsGenerales() {
        return identidad.listarAdminsGenerales();
    }

    public record NuevoAdminGeneral(@NotBlank @Email String email, @Size(max = 500) String nota) {
    }

    @PostMapping("/identidad/admins-generales")
    public Map<String, Object> concederAdminGeneral(@Valid @RequestBody NuevoAdminGeneral req,
                                                    @AuthenticationPrincipal AuthenticatedUser usuario) {
        identidad.concederAdminGeneral(req.email(), req.nota(), usuario.email());
        audit.ok(usuario.email(), "ADMIN_GENERAL_ALTA", "usuario/" + req.email(), Map.of());
        return Map.of("guardado", true);
    }

    @DeleteMapping("/identidad/admins-generales")
    public Map<String, Object> revocarAdminGeneral(@RequestParam @NotBlank @Email String email,
                                                   @AuthenticationPrincipal AuthenticatedUser usuario) {
        identidad.revocarAdminGeneral(email, usuario.email());
        audit.ok(usuario.email(), "ADMIN_GENERAL_BAJA", "usuario/" + email, Map.of());
        return Map.of("revocado", true);
    }

    @GetMapping("/identidad/admins-area")
    public List<IdentidadService.AdminDeArea> adminsDeArea() {
        return identidad.listarAdminsDeArea();
    }

    public record NuevoAdminDeArea(@NotBlank @Email String email, @NotBlank String areaClave) {
    }

    @PostMapping("/identidad/admins-area")
    public Map<String, Object> agregarAdminDeArea(@Valid @RequestBody NuevoAdminDeArea req,
                                                  @AuthenticationPrincipal AuthenticatedUser usuario) {
        identidad.agregarAdminDeArea(req.email(), req.areaClave(), usuario.email());
        audit.ok(usuario.email(), "ADMIN_AREA_ALTA", "area/" + req.areaClave(),
                Map.of("email", req.email()));
        return Map.of("guardado", true);
    }

    @DeleteMapping("/identidad/admins-area/{id}")
    public Map<String, Object> quitarAdminDeArea(@PathVariable long id,
                                                 @AuthenticationPrincipal AuthenticatedUser usuario) {
        identidad.quitarAdminDeArea(id);
        audit.ok(usuario.email(), "ADMIN_AREA_BAJA", "adminArea/" + id, Map.of());
        return Map.of("eliminado", true);
    }

    /**
     * Roles del flujo documental. El de administrador general no se concede aqui: viene de
     * ADMIN_EMAILS o de admin_general, y ya implica acceso a todas las bandejas.
     */
    @GetMapping("/identidad/roles")
    public List<IdentidadService.RolAsignado> roles() {
        return identidad.listarRoles();
    }

    public record NuevoRol(@NotBlank @Email String email, @NotBlank String rol) {
    }

    @PostMapping("/identidad/roles")
    public Map<String, Object> asignarRol(@Valid @RequestBody NuevoRol req,
                                          @AuthenticationPrincipal AuthenticatedUser usuario) {
        identidad.asignarRol(req.email(), req.rol(), usuario.email());
        audit.ok(usuario.email(), "ROL_ASIGNADO", "usuario/" + req.email(),
                Map.of("rol", req.rol()));
        return Map.of("guardado", true);
    }

    @DeleteMapping("/identidad/roles/{id}")
    public Map<String, Object> quitarRol(@PathVariable long id,
                                         @AuthenticationPrincipal AuthenticatedUser usuario) {
        identidad.quitarRol(id);
        audit.ok(usuario.email(), "ROL_RETIRADO", "rol/" + id, Map.of());
        return Map.of("eliminado", true);
    }

    // --- Auditoria -------------------------------------------------------------------

    /**
     * Registro de actividad. Por defecto muestra solo lo que no salio bien, que es donde
     * aparecen los patrones anomalos que interesa vigilar.
     */
    @GetMapping("/auditoria")
    public Page<AuditLog> auditoria(@RequestParam(required = false) String usuario,
                                    @RequestParam(defaultValue = "true") boolean soloIncidencias,
                                    @RequestParam(defaultValue = "0") int pagina,
                                    @RequestParam(defaultValue = "50") int tamano) {
        PageRequest paginacion = PageRequest.of(pagina, Math.min(tamano, 200));
        if (usuario != null && !usuario.isBlank()) {
            return auditoria.findByActorEmailIgnoreCaseOrderByTsDesc(usuario.trim(), paginacion);
        }
        if (soloIncidencias) {
            return auditoria.findByResultadoNotOrderByTsDesc(AuditLog.OK, paginacion);
        }
        return auditoria.findAll(paginacion);
    }
}
