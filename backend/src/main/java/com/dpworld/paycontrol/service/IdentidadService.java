package com.dpworld.paycontrol.service;

import com.dpworld.paycontrol.config.PaycontrolProperties;
import com.dpworld.paycontrol.graph.GraphUsersClient;
import com.dpworld.paycontrol.security.AuthenticatedUser;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Relaciona el correo con el que alguien inicia sesion con su identidad en SharePoint.
 *
 * <h2>Por que hace falta</h2>
 *
 * La misma persona aparece con dos direcciones distintas y ningun sistema las relaciona:
 *
 * <pre>
 *   Login de la aplicacion   eramirezq@pe.dpworld.com     (anticipo.email_usuario)
 *   Claims de SharePoint     eduardo.ramirezq@dpworld.com (ejecutivo.email)
 * </pre>
 *
 * Sin este puente, un ejecutivo no puede rendir los anticipos que se piden a su nombre — porque
 * el sistema no sabe que es el — ni queda bloqueado por ellos.
 *
 * <h2>Como se resuelve</h2>
 *
 * Por orden de fiabilidad:
 * <ol>
 *   <li><b>GRAPH</b>: el directorio afirma que ambas direcciones son del mismo objeto. Es la
 *       unica fuente autoritativa y la unica que cubre a quien nunca registro un anticipo.</li>
 *   <li><b>HISTORICO</b>: la direccion derivada por patron aparece de verdad en anticipos
 *       registrados a nombre de ese mismo ejecutivo. El patron propone y el dato confirma.</li>
 *   <li><b>DERIVADO</b>: solo el patron. Queda sin verificar y NO concede permisos.</li>
 * </ol>
 *
 * <p>Esa distincion no es burocracia. {@code andrea.tapia@dpworld.com} deriva a
 * {@code atapia@pe.dpworld.com}, que podria ser cualquier otra persona apellidada Tapia; tratar
 * esa suposicion como un hecho daria acceso a los anticipos de un tercero. Un alias sin verificar
 * se muestra en el panel de administracion para que alguien lo confirme.
 */
@Service
public class IdentidadService {

    private static final Logger log = LoggerFactory.getLogger(IdentidadService.class);

    /** Dominio con el que se inicia sesion, distinto del que usan las columnas de persona. */
    private static final String DOMINIO_LOGIN = "@pe.dpworld.com";

    /**
     * Valor de relleno para las consultas {@code IN (:nombres)}.
     *
     * <p>Un {@code IN} vacio no es SQL valido, y quien no es ejecutivo no aporta ningun nombre.
     * Este centinela mantiene la lista con al menos un elemento sin poder coincidir con nadie:
     * ningun nombre de persona lleva guiones bajos.
     *
     * <p>Es una constante y no un literal repetido por una razon concreta: cuando estuvo escrito
     * a mano en dos servicios, en uno de ellos el espacio inicial acabo siendo un byte nulo, y
     * Postgres rechaza el 0x00 en texto. El sintoma no se parecia en nada a la causa.
     */
    public static final String SIN_EJECUTIVO = "__sin_ejecutivo__";

    /** El rol se consulta en cada peticion; releerlo cada minuto basta y ahorra dos consultas. */
    private static final long VIGENCIA_CACHE_ADMINS = java.util.concurrent.TimeUnit.MINUTES.toNanos(1);

    private final JdbcClient jdbc;
    private final GraphUsersClient directorio;
    private final PaycontrolProperties props;

    private volatile Set<String> cacheAdmins;
    private volatile long cacheAdminsExpira;

    private final java.util.concurrent.ConcurrentMap<String, Set<AuthenticatedUser.Role>> cacheRoles =
            new java.util.concurrent.ConcurrentHashMap<>();
    private volatile long cacheRolesExpira;

    public IdentidadService(JdbcClient jdbc, GraphUsersClient directorio, PaycontrolProperties props) {
        this.jdbc = jdbc;
        this.directorio = directorio;
        this.props = props;
    }

    // ---------------------------------------------------------------------------------
    // Consultas
    // ---------------------------------------------------------------------------------

    /**
     * Nombres de ejecutivo que corresponden a quien inicia sesion con este correo.
     *
     * <p>Devuelve varios porque un mismo ejecutivo figura una vez por area en la lista de
     * cuentas, y porque el nombre es lo que guarda {@code anticipo.solicitante}.
     */
    public List<String> nombresDeEjecutivo(String emailLogin) {
        if (emailLogin == null || emailLogin.isBlank()) {
            return List.of();
        }
        return jdbc.sql("""
                    SELECT DISTINCT e.nombre
                    FROM persona_alias pa
                    JOIN ejecutivo e ON LOWER(e.email) = LOWER(pa.email_claims)
                    WHERE pa.email_login = :login AND pa.verificado
                    """)
                .param("login", emailLogin.trim().toLowerCase(Locale.ROOT))
                .query(String.class)
                .list();
    }

    /**
     * Los nombres de {@link #nombresDeEjecutivo} listos para un {@code IN}: en minusculas y con
     * el centinela que impide que la lista quede vacia.
     */
    public List<String> nombresParaConsulta(String emailLogin) {
        List<String> nombres = new ArrayList<>(nombresDeEjecutivo(emailLogin).stream()
                .map(n -> n.toLowerCase(Locale.ROOT))
                .toList());
        nombres.add(SIN_EJECUTIVO);
        return nombres;
    }

    /** Si administra al menos un area. Lo usa el tablero para dar acceso sin rol explicito. */
    public boolean administraAlgunArea(String email) {
        return !areasAdministradas(email).isEmpty();
    }

    /** Areas cuyo alcance administra este usuario. Vacio si no es administrador de area. */
    public Set<String> areasAdministradas(String email) {
        if (email == null || email.isBlank()) {
            return Set.of();
        }
        return new LinkedHashSet<>(jdbc.sql(
                        "SELECT area_clave FROM admin_area WHERE email = :email AND activo")
                .param("email", email.trim().toLowerCase(Locale.ROOT))
                .query(String.class)
                .list());
    }

    /**
     * Cierto si el usuario administra el area de un anticipo.
     *
     * <p>{@code anticipo.area} guarda la etiqueta ("Dry", "FFWW Operaciones") mientras que las
     * areas de aprobacion usan la clave en mayusculas ("DRY", "FFWW OPERACIONES"). Comparar sin
     * normalizar dejaria a todo administrador de area sin alcance, en silencio.
     */
    public boolean administraArea(String email, String areaDelAnticipo) {
        if (areaDelAnticipo == null || areaDelAnticipo.isBlank()) {
            return false;
        }
        String clave = areaDelAnticipo.trim().toUpperCase(Locale.ROOT);
        return areasAdministradas(email).stream().anyMatch(a -> a.equalsIgnoreCase(clave));
    }

    // ---------------------------------------------------------------------------------
    // Administradores generales
    // ---------------------------------------------------------------------------------

    /**
     * Administradores definidos en la configuracion del servidor. No se pueden revocar desde la
     * aplicacion: son la via de recuperacion si alguien deja la tabla sin ningun administrador.
     */
    public boolean esAdminDeArranque(String email) {
        List<String> admins = props.rules().adminEmails();
        return admins != null && email != null
               && admins.stream().anyMatch(a -> a.trim().equalsIgnoreCase(email.trim()));
    }

    /**
     * Rol de administrador general, por cualquiera de las dos vias.
     *
     * <p>Se consulta en cada peticion, asi que el conjunto se mantiene en memoria y se relee
     * cuando caduca o cuando alguien lo cambia. Sin eso serian dos consultas por peticion para
     * un dato que cambia unas pocas veces al ano.
     */
    public boolean esAdminGeneral(String email) {
        if (email == null || email.isBlank()) {
            return false;
        }
        return esAdminDeArranque(email)
               || adminsEnBaseDeDatos().contains(email.trim().toLowerCase(Locale.ROOT));
    }

    private Set<String> adminsEnBaseDeDatos() {
        Set<String> cacheados = cacheAdmins;
        if (cacheados != null && System.nanoTime() < cacheAdminsExpira) {
            return cacheados;
        }
        Set<String> frescos = new LinkedHashSet<>(
                jdbc.sql("SELECT email FROM admin_general WHERE activo").query(String.class).list());
        cacheAdmins = frescos;
        cacheAdminsExpira = System.nanoTime() + VIGENCIA_CACHE_ADMINS;
        return frescos;
    }

    private void invalidarCacheAdmins() {
        cacheAdminsExpira = 0L;
    }

    public record AdminGeneral(String email, boolean deArranque, String creadoPor, String nota) {
    }

    public List<AdminGeneral> listarAdminsGenerales() {
        List<AdminGeneral> todos = new ArrayList<>();
        for (String e : props.rules().adminEmails() == null ? List.<String>of() : props.rules().adminEmails()) {
            if (!e.isBlank()) {
                todos.add(new AdminGeneral(e.trim().toLowerCase(Locale.ROOT), true, "configuración",
                        "Definido en ADMIN_EMAILS. No se puede revocar desde aquí."));
            }
        }
        todos.addAll(jdbc.sql("SELECT email, creado_por, nota FROM admin_general WHERE activo ORDER BY email")
                .query((rs, n) -> new AdminGeneral(rs.getString("email"), false,
                        rs.getString("creado_por"), rs.getString("nota")))
                .list());
        return todos;
    }

    /**
     * Concede el rol de administrador general.
     *
     * <p>Quien llama debe serlo ya. Es la regla que evita la escalada: sin ella, cualquiera que
     * alcanzase este endpoint —por un fallo de configuracion de rutas, por una sesion robada de
     * alguien con acceso parcial— podria ampliarse los permisos hasta el maximo y quedarse.
     */
    @Transactional
    public void concederAdminGeneral(String email, String nota, String solicitante) {
        exigirAdminGeneral(solicitante);
        if (email == null || !email.contains("@")) {
            throw new ReglaNegocioException("Indique un correo valido");
        }
        prepararAccesoParaRol(email);
        jdbc.sql("""
                    INSERT INTO admin_general (email, creado_por, nota)
                    VALUES (:email, :por, :nota)
                    ON CONFLICT (email) DO UPDATE SET activo = TRUE, creado_por = EXCLUDED.creado_por,
                                                      nota = EXCLUDED.nota
                    """)
                .param("email", email.trim().toLowerCase(Locale.ROOT))
                .param("por", solicitante)
                .param("nota", nota)
                .update();
        invalidarCacheAdmins();
        log.warn("{} concedio el rol de administrador general a {}", solicitante, email);
    }

    /**
     * Revoca el rol.
     *
     * <p>Tres salvaguardas, y las tres existen por un modo de fallo concreto: nadie puede
     * revocarse a si mismo (un clic no debe dejar sin acceso a quien esta operando), no se puede
     * vaciar la lista (quedarse sin ningun administrador obliga a tocar el servidor), y los de
     * ADMIN_EMAILS no estan aqui, asi que la via de recuperacion sobrevive a cualquier error.
     */
    @Transactional
    public void revocarAdminGeneral(String email, String solicitante) {
        exigirAdminGeneral(solicitante);
        String objetivo = email == null ? "" : email.trim().toLowerCase(Locale.ROOT);

        if (objetivo.equalsIgnoreCase(solicitante.trim())) {
            throw new ReglaNegocioException(
                    "No puede revocarse el rol a si mismo. Pidaselo a otro administrador.");
        }
        if (esAdminDeArranque(objetivo)) {
            throw new ReglaNegocioException(
                    "Ese administrador viene de la configuracion del servidor y no se revoca desde aqui");
        }

        int actualizadas = jdbc.sql("UPDATE admin_general SET activo = FALSE WHERE email = :email AND activo")
                .param("email", objetivo)
                .update();
        if (actualizadas == 0) {
            throw new ReglaNegocioException("Ese correo no es administrador general");
        }
        invalidarCacheAdmins();
        log.warn("{} revoco el rol de administrador general a {}", solicitante, objetivo);
    }

    /**
     * Antes de conceder un rol. Una agencia de aduana es solo solicitante (F6): se lee la tabla
     * directamente, activa o no, porque una agencia desactivada tampoco debe quedar con roles
     * para cuando se reactive.
     */
    private void prepararAccesoParaRol(String email) {
        boolean agencia = jdbc.sql("SELECT EXISTS (SELECT 1 FROM acceso_autorizado WHERE email = :e AND tipo = 'AGENCIA')")
                .param("e", email.trim().toLowerCase(Locale.ROOT))
                .query(Boolean.class).single();
        if (agencia) {
            throw new ReglaNegocioException("Ese correo es de una agencia de aduana: solo puede registrar y rendir sus "
                    + "anticipos, no recibir roles.");
        }
        // Quien recibe un rol entra: se anade a la lista como interno si aun no estaba. Si estaba
        // desactivado se respeta; el rol no reactiva el acceso.
        jdbc.sql("""
                    INSERT INTO acceso_autorizado (email, tipo, origen, creado_por, nota)
                    VALUES (:e, 'INTERNO', 'AUTOMATICO', 'sincronizacion', 'Recibió un rol')
                    ON CONFLICT (email) DO NOTHING
                    """)
                .param("e", email.trim().toLowerCase(Locale.ROOT))
                .update();
    }

    private void exigirAdminGeneral(String email) {
        if (!esAdminGeneral(email)) {
            throw new ReglaNegocioException("Solo un administrador general puede cambiar este rol");
        }
    }

    /**
     * Quien puede rendir o justificar un anticipo.
     *
     * <p>Tres titulos, y basta con uno:
     * <ul>
     *   <li>quien lo registro, porque es quien tiene la documentacion en la mano;</li>
     *   <li>el ejecutivo a cuyo nombre se pidio, porque el dinero responde a su gestion y no
     *       puede depender de que quien lo tramito siga disponible;</li>
     *   <li>un administrador, general o del area del anticipo.</li>
     * </ul>
     *
     * <p>Que el ejecutivo pueda rendir es lo que evita el bloqueo cruzado que dejaba a un area
     * entera parada cuando quien tramito el anticipo estaba de vacaciones.
     */
    public boolean puedeRendir(String emailRegistrante, String solicitante, String areaAnticipo,
                               String emailUsuario, boolean esAdminGeneral) {
        if (emailUsuario == null) {
            return false;
        }
        if (esAdminGeneral || administraArea(emailUsuario, areaAnticipo)) {
            return true;
        }
        if (emailRegistrante != null && emailRegistrante.equalsIgnoreCase(emailUsuario)) {
            return true;
        }
        return solicitante != null
               && nombresDeEjecutivo(emailUsuario).stream().anyMatch(solicitante::equalsIgnoreCase);
    }

    // ---------------------------------------------------------------------------------
    // Roles del flujo documental
    // ---------------------------------------------------------------------------------

    /**
     * Roles de bandeja concedidos a este correo.
     *
     * <p>Se consulta en cada peticion, de ahi la cache breve. El administrador general no
     * necesita figurar: {@link com.dpworld.paycontrol.security.AuthenticatedUser#tieneRol}
     * ya lo da por incluido en todos.
     */
    public Set<AuthenticatedUser.Role> rolesDeFlujo(String email) {
        if (email == null || email.isBlank()) {
            return Set.of();
        }
        String clave = email.trim().toLowerCase(Locale.ROOT);
        Set<AuthenticatedUser.Role> cacheado = cacheRoles.get(clave);
        if (cacheado != null && System.nanoTime() < cacheRolesExpira) {
            return cacheado;
        }
        if (System.nanoTime() >= cacheRolesExpira) {
            cacheRoles.clear();
            cacheRolesExpira = System.nanoTime() + VIGENCIA_CACHE_ADMINS;
        }
        Set<AuthenticatedUser.Role> roles = new LinkedHashSet<>(
                jdbc.sql("SELECT rol FROM usuario_rol WHERE email = :email AND activo")
                        .param("email", clave)
                        .query(String.class)
                        .list()
                        .stream()
                        .map(IdentidadService::aRol)
                        .filter(java.util.Objects::nonNull)
                        .toList());
        cacheRoles.put(clave, roles);
        return roles;
    }

    private static AuthenticatedUser.Role aRol(String texto) {
        try {
            return AuthenticatedUser.Role.valueOf(texto);
        } catch (IllegalArgumentException e) {
            // Un rol retirado del enum no debe impedir que el usuario entre.
            log.warn("Rol desconocido en usuario_rol: {}", texto);
            return null;
        }
    }

    /**
     * Areas generales que ve una bandeja. Vacio significa todas.
     *
     * <p>Costos solo atiende "Costos" y "Servicios Logisticos Integrales"; Mesa de Partes y
     * Contabilidad son transversales y no tienen filas, que es como se expresa "sin limite".
     */
    public Set<String> alcanceDelRol(AuthenticatedUser.Role rol) {
        return new LinkedHashSet<>(
                jdbc.sql("SELECT area_general FROM rol_alcance WHERE rol = :rol")
                        .param("rol", rol.name())
                        .query(String.class)
                        .list());
    }

    public record RolAsignado(long id, String email, String rol, boolean activo) {
    }

    public List<RolAsignado> listarRoles() {
        return jdbc.sql("SELECT id, email, rol, activo FROM usuario_rol ORDER BY rol, email")
                .query((rs, n) -> new RolAsignado(rs.getLong("id"), rs.getString("email"),
                        rs.getString("rol"), rs.getBoolean("activo")))
                .list();
    }

    @Transactional
    public void asignarRol(String email, String rol, String creadoPor) {
        if (email == null || !email.contains("@")) {
            throw new ReglaNegocioException("Indique un correo valido");
        }
        AuthenticatedUser.Role valido = aRol(rol == null ? "" : rol.trim().toUpperCase(Locale.ROOT));
        if (valido == null || valido == AuthenticatedUser.Role.ADMIN
            || valido == AuthenticatedUser.Role.SOLICITANTE) {
            throw new ReglaNegocioException("Ese rol no se concede desde el panel");
        }
        prepararAccesoParaRol(email);
        jdbc.sql("""
                    INSERT INTO usuario_rol (email, rol, creado_por)
                    VALUES (:email, :rol, :por)
                    ON CONFLICT (email, rol) DO UPDATE SET activo = TRUE
                    """)
                .param("email", email.trim().toLowerCase(Locale.ROOT))
                .param("rol", valido.name())
                .param("por", creadoPor)
                .update();
        cacheRolesExpira = 0L;
    }

    @Transactional
    public void quitarRol(long id) {
        jdbc.sql("UPDATE usuario_rol SET activo = FALSE WHERE id = :id").param("id", id).update();
        cacheRolesExpira = 0L;
    }

    // ---------------------------------------------------------------------------------
    // Resolucion
    // ---------------------------------------------------------------------------------

    public record ResultadoResolucion(int total, int porGraph, int porHistorico, int sinVerificar,
                                      int retirados) {
    }

    /**
     * Recalcula los alias de todos los ejecutivos activos.
     *
     * <p>Se ejecuta despues de sincronizar la lista de cuentas: es alli donde aparecen los
     * ejecutivos nuevos, y hasta que no tienen alias no pueden rendir lo suyo.
     *
     * <p>Nunca degrada un alias: si Graph deja de responder, el que ya estaba verificado sigue
     * estandolo. Perder permisos porque el directorio tuvo una mala tarde seria peor que
     * conservar un dato de ayer.
     */
    @Transactional
    public ResultadoResolucion resolverAlias() {
        List<Ejecutivo> ejecutivos = jdbc.sql("""
                        SELECT DISTINCT nombre, LOWER(email) AS email
                        FROM ejecutivo
                        WHERE activo AND email IS NOT NULL AND email <> ''
                        """)
                .query((rs, n) -> new Ejecutivo(rs.getString("nombre"), rs.getString("email")))
                .list();

        int porGraph = 0;
        int porHistorico = 0;
        int sinVerificar = 0;

        for (Ejecutivo e : ejecutivos) {
            String login = resolverPorDirectorio(e.email());
            String origen = "GRAPH";

            if (login == null) {
                login = derivarLogin(e.email());
                origen = confirmadoEnHistorico(login, e.nombre()) ? "HISTORICO" : "DERIVADO";
            }
            if (login == null) {
                continue;
            }

            boolean verificado = !"DERIVADO".equals(origen);
            guardar(login, e.email(), e.nombre(), origen, verificado);

            if ("GRAPH".equals(origen)) {
                porGraph++;
            } else if ("HISTORICO".equals(origen)) {
                porHistorico++;
            } else {
                sinVerificar++;
            }
        }

        int retirados = retirarAliasHuerfanos(ejecutivos.isEmpty());

        log.info("Alias de identidad: {} por directorio, {} confirmados por historico, "
                 + "{} sin verificar, {} huerfanos retirados",
                porGraph, porHistorico, sinVerificar, retirados);
        if (porGraph == 0 && !ejecutivos.isEmpty()) {
            log.warn("El directorio no resolvio ningun alias. Revise el permiso User.Read.All: "
                     + "sin el, los ejecutivos que nunca registraron un anticipo se quedan sin "
                     + "poder rendir lo suyo.");
        }
        return new ResultadoResolucion(ejecutivos.size(), porGraph, porHistorico, sinVerificar,
                retirados);
    }

    /**
     * Retira los alias sin verificar que ya no corresponden a ningun ejecutivo activo.
     *
     * <p>Sin esto, dar de baja a alguien lo dejaba para siempre en la pantalla de identidad:
     * el contador de la sincronizacion decia cero pendientes —porque cuenta ejecutivos sin
     * correo— mientras la lista seguia mostrando filas de gente cesada.
     *
     * <p>Se limita a los NO verificados a proposito. Un alias verificado sigue haciendo falta
     * despues de la baja: el nombre de esa persona esta escrito en anticipos historicos y el
     * cruce entre su correo de acceso y el de SharePoint es lo que permite atribuir su deuda y
     * leer lo suyo. Un alias sin verificar, en cambio, no concede ningun permiso: es solo una
     * deduccion pendiente de confirmar, y de alguien que ya no esta no hay nada que confirmar.
     *
     * <p>Si la pasada no vio ningun ejecutivo no se toca nada, por la misma razon que en las
     * demas reconciliaciones: es indistinguible de un fallo de lectura.
     */
    private int retirarAliasHuerfanos(boolean pasadaVacia) {
        if (pasadaVacia) {
            return 0;
        }
        return jdbc.sql("""
                        DELETE FROM persona_alias
                        WHERE NOT verificado
                          AND LOWER(TRIM(email_claims)) NOT IN (
                              SELECT LOWER(TRIM(email)) FROM ejecutivo
                              WHERE activo AND email IS NOT NULL AND email <> '')
                        """)
                .update();
    }

    private record Ejecutivo(String nombre, String email) {
    }

    /** Pregunta al directorio por las demas direcciones de esa persona. */
    private String resolverPorDirectorio(String emailClaims) {
        try {
            List<String> direcciones = directorio.direccionesDe(emailClaims);
            return direcciones.stream()
                    .filter(d -> d.endsWith(DOMINIO_LOGIN))
                    .findFirst()
                    .orElse(null);
        } catch (Exception ex) {
            // Un fallo aqui no debe detener la sincronizacion: se cae al patron, que para la
            // mayoria de ejecutivos queda confirmado por el historico.
            log.debug("El directorio no resolvio {}: {}", emailClaims, ex.getMessage());
            return null;
        }
    }

    /**
     * Deriva la direccion de login a partir de la de claims.
     *
     * <p>{@code eduardo.ramirezq@dpworld.com} -> {@code eramirezq@pe.dpworld.com}: inicial del
     * nombre mas todo lo que sigue al primer punto. Es una conjetura sobre la convencion de la
     * empresa, no una regla garantizada, y por eso su resultado nace sin verificar.
     */
    static String derivarLogin(String emailClaims) {
        if (emailClaims == null) {
            return null;
        }
        int arroba = emailClaims.indexOf('@');
        if (arroba < 1) {
            return null;
        }
        String local = emailClaims.substring(0, arroba).toLowerCase(Locale.ROOT);
        int punto = local.indexOf('.');
        if (punto < 1 || punto + 1 >= local.length()) {
            return null;
        }
        return local.charAt(0) + local.substring(punto + 1) + DOMINIO_LOGIN;
    }

    /** El login derivado aparece registrando anticipos a nombre de ese mismo ejecutivo. */
    private boolean confirmadoEnHistorico(String login, String nombre) {
        if (login == null) {
            return false;
        }
        Integer coincidencias = jdbc.sql("""
                        SELECT COUNT(*) FROM anticipo
                        WHERE LOWER(email_usuario) = :login AND LOWER(solicitante) = LOWER(:nombre)
                        """)
                .param("login", login)
                .param("nombre", nombre)
                .query(Integer.class)
                .single();
        return coincidencias != null && coincidencias > 0;
    }

    private void guardar(String login, String claims, String nombre, String origen, boolean verificado) {
        jdbc.sql("""
                    INSERT INTO persona_alias (email_login, email_claims, nombre, origen, verificado)
                    VALUES (:login, :claims, :nombre, :origen, :verificado)
                    ON CONFLICT (email_login) DO UPDATE SET
                        email_claims = EXCLUDED.email_claims,
                        nombre = EXCLUDED.nombre,
                        -- Un alias fijado a mano no se pisa: alguien ya decidio sobre el.
                        origen = CASE WHEN persona_alias.origen = 'MANUAL'
                                      THEN 'MANUAL' ELSE EXCLUDED.origen END,
                        verificado = persona_alias.verificado OR EXCLUDED.verificado,
                        actualizado_en = NOW()
                    """)
                .param("login", login)
                .param("claims", claims)
                .param("nombre", nombre)
                .param("origen", origen)
                .param("verificado", verificado)
                .update();
    }

    // ---------------------------------------------------------------------------------
    // Administracion
    // ---------------------------------------------------------------------------------

    public record Alias(String emailLogin, String emailClaims, String nombre, String origen,
                        boolean verificado, String nota) {
    }

    public List<Alias> listarAlias(boolean soloSinVerificar) {
        String filtro = soloSinVerificar ? " WHERE NOT verificado " : "";
        return jdbc.sql("SELECT email_login, email_claims, nombre, origen, verificado, nota "
                        + "FROM persona_alias" + filtro + " ORDER BY verificado, nombre")
                .query((rs, n) -> new Alias(
                        rs.getString("email_login"),
                        rs.getString("email_claims"),
                        rs.getString("nombre"),
                        rs.getString("origen"),
                        rs.getBoolean("verificado"),
                        rs.getString("nota")))
                .list();
    }

    /** Fija un alias a mano. Queda como MANUAL y ninguna sincronizacion posterior lo pisa. */
    @Transactional
    public void fijarAlias(String emailLogin, String emailClaims, String nombre, String nota) {
        if (emailLogin == null || !emailLogin.contains("@") || emailClaims == null) {
            throw new ReglaNegocioException("Indique el correo de inicio de sesion y el de SharePoint");
        }
        jdbc.sql("""
                    INSERT INTO persona_alias (email_login, email_claims, nombre, origen, verificado, nota)
                    VALUES (:login, :claims, :nombre, 'MANUAL', TRUE, :nota)
                    ON CONFLICT (email_login) DO UPDATE SET
                        email_claims = EXCLUDED.email_claims,
                        nombre = EXCLUDED.nombre,
                        origen = 'MANUAL',
                        verificado = TRUE,
                        nota = EXCLUDED.nota,
                        actualizado_en = NOW()
                    """)
                .param("login", emailLogin.trim().toLowerCase(Locale.ROOT))
                .param("claims", emailClaims.trim().toLowerCase(Locale.ROOT))
                .param("nombre", nombre)
                .param("nota", nota)
                .update();
    }

    @Transactional
    public void eliminarAlias(String emailLogin) {
        jdbc.sql("DELETE FROM persona_alias WHERE email_login = :login")
                .param("login", emailLogin.trim().toLowerCase(Locale.ROOT))
                .update();
    }

    public record AdminDeArea(long id, String email, String areaClave, boolean activo) {
    }

    public List<AdminDeArea> listarAdminsDeArea() {
        return jdbc.sql("SELECT id, email, area_clave, activo FROM admin_area ORDER BY area_clave, email")
                .query((rs, n) -> new AdminDeArea(
                        rs.getLong("id"), rs.getString("email"),
                        rs.getString("area_clave"), rs.getBoolean("activo")))
                .list();
    }

    @Transactional
    public void agregarAdminDeArea(String email, String areaClave, String creadoPor) {
        if (email == null || !email.contains("@")) {
            throw new ReglaNegocioException("Indique un correo valido");
        }
        if (areaClave == null || areaClave.isBlank()) {
            throw new ReglaNegocioException("Indique el area");
        }
        prepararAccesoParaRol(email);
        jdbc.sql("""
                    INSERT INTO admin_area (email, area_clave, creado_por)
                    VALUES (:email, :area, :por)
                    ON CONFLICT (email, area_clave) DO UPDATE SET activo = TRUE
                    """)
                .param("email", email.trim().toLowerCase(Locale.ROOT))
                .param("area", areaClave.trim().toUpperCase(Locale.ROOT))
                .param("por", creadoPor)
                .update();
    }

    @Transactional
    public void quitarAdminDeArea(long id) {
        jdbc.sql("UPDATE admin_area SET activo = FALSE WHERE id = :id").param("id", id).update();
    }

    /** Correos de claims de los ejecutivos sin alias, para avisar en el panel. */
    public List<String> ejecutivosSinAlias() {
        return jdbc.sql("""
                    SELECT DISTINCT e.nombre || ' <' || e.email || '>'
                    FROM ejecutivo e
                    WHERE e.activo AND e.email IS NOT NULL
                      AND NOT EXISTS (
                          SELECT 1 FROM persona_alias pa
                          WHERE LOWER(pa.email_claims) = LOWER(e.email) AND pa.verificado)
                    ORDER BY 1
                    """)
                .query(String.class)
                .list();
    }

    /** Todas las direcciones que identifican al usuario: la de login y la de claims. */
    public List<String> direccionesDe(String emailLogin) {
        List<String> todas = new ArrayList<>();
        todas.add(emailLogin.trim().toLowerCase(Locale.ROOT));
        todas.addAll(jdbc.sql("SELECT email_claims FROM persona_alias WHERE email_login = :login")
                .param("login", emailLogin.trim().toLowerCase(Locale.ROOT))
                .query(String.class)
                .list());
        return todas;
    }
}
