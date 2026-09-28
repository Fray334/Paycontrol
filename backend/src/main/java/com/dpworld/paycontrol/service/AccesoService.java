package com.dpworld.paycontrol.service;

import com.dpworld.paycontrol.config.PaycontrolProperties;
import com.dpworld.paycontrol.security.AuditService;
import com.dpworld.paycontrol.security.CuentasFirebase;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Lista blanca de acceso y autorregistro (F6). Ver docs/specs/acceso-lista-blanca.md.
 *
 * <p>Sustituye al filtro por dominio: las agencias de aduana entran con correos de cualquier
 * proveedor, asi que lo que se autoriza es el correo. {@link #autorizacion} se consulta en cada
 * peticion; desactivar un correo corta el acceso en la siguiente.
 */
@Service
public class AccesoService {

    private static final Logger log = LoggerFactory.getLogger(AccesoService.class);

    /** Lo que admite la columna: sin espacios, una sola arroba y algo a cada lado. */
    private static final Pattern FORMATO = Pattern.compile("^[^\\s@;,]+@[^\\s@;,]+\\.[^\\s@;,]+$");

    /** Un enlace por correo por minuto y cinco al dia, salvo los que pide un administrador. */
    static final int SEGUNDOS_ENTRE_ENLACES = 60;
    static final int ENLACES_POR_DIA = 5;

    private static final long VIGENCIA_CACHE = 60_000_000_000L;

    public enum Tipo { INTERNO, AGENCIA }

    public record Autorizacion(String email, Tipo tipo) {
        public boolean esAgencia() {
            return tipo == Tipo.AGENCIA;
        }
    }

    private final JdbcClient jdbc;
    private final PaycontrolProperties props;
    private final ObjectProvider<CuentasFirebase> cuentas;
    private final CorreoService correo;
    private final AuditService audit;

    private volatile Map<String, Autorizacion> cache;
    private volatile long cacheExpira;

    private final ExecutorService ejecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "enlaces-acceso");
        t.setDaemon(true);
        return t;
    });

    public AccesoService(JdbcClient jdbc, PaycontrolProperties props, ObjectProvider<CuentasFirebase> cuentas,
                         CorreoService correo, AuditService audit) {
        this.jdbc = jdbc;
        this.props = props;
        this.cuentas = cuentas;
        this.correo = correo;
        this.audit = audit;
    }

    // ---------------------------------------------------------------------------------
    // Comprobacion en cada peticion
    // ---------------------------------------------------------------------------------

    /**
     * Si el correo puede entrar y como. El administrador de arranque ({@code ADMIN_EMAILS}) entra
     * siempre: es la via de recuperacion y no puede depender de una tabla.
     */
    public Optional<Autorizacion> autorizacion(String email) {
        String e = normalizar(email);
        if (e.isEmpty()) {
            return Optional.empty();
        }
        if (esAdminDeArranque(e)) {
            return Optional.of(new Autorizacion(e, Tipo.INTERNO));
        }
        return Optional.ofNullable(autorizados().get(e));
    }

    public boolean esAgencia(String email) {
        return autorizacion(email).map(Autorizacion::esAgencia).orElse(false);
    }

    private Map<String, Autorizacion> autorizados() {
        Map<String, Autorizacion> c = cache;
        if (c != null && System.nanoTime() < cacheExpira) {
            return c;
        }
        Map<String, Autorizacion> frescos = new HashMap<>();
        jdbc.sql("SELECT email, tipo FROM acceso_autorizado WHERE activo")
                .query((rs, n) -> new Autorizacion(rs.getString("email"), Tipo.valueOf(rs.getString("tipo"))))
                .list()
                .forEach(a -> frescos.put(a.email(), a));
        cache = frescos;
        cacheExpira = System.nanoTime() + VIGENCIA_CACHE;
        return frescos;
    }

    private void invalidar() {
        cacheExpira = 0L;
    }

    private boolean esAdminDeArranque(String email) {
        List<String> admins = props.rules().adminEmails();
        return admins != null && admins.stream().anyMatch(a -> a.trim().equalsIgnoreCase(email));
    }

    // ---------------------------------------------------------------------------------
    // Fuente automatica
    // ---------------------------------------------------------------------------------

    /**
     * Anade al personal de DP World que ya usa el sistema: quien registro anticipos, los
     * ejecutivos activos (por su correo de acceso) y quien tiene un rol. No toca filas
     * existentes, asi que un correo desactivado a mano no vuelve.
     */
    @Transactional
    public int actualizarAutomaticos() {
        int nuevos = jdbc.sql("""
                    INSERT INTO acceso_autorizado (email, tipo, origen, creado_por, nota)
                    SELECT e, 'INTERNO', 'AUTOMATICO', 'sincronizacion', fuente FROM (
                        SELECT DISTINCT ON (e) e, fuente FROM (
                            SELECT lower(trim(email_usuario)) e, 'Registró anticipos' fuente, 1 orden
                              FROM anticipo WHERE email_usuario IS NOT NULL
                            UNION ALL
                            SELECT lower(trim(pa.email_login)), 'Ejecutivo', 2
                              FROM ejecutivo j JOIN persona_alias pa ON lower(pa.email_claims) = lower(j.email)
                             WHERE j.activo AND pa.verificado
                            UNION ALL
                            SELECT lower(trim(email)), 'Administrador general', 3 FROM admin_general WHERE activo
                            UNION ALL
                            SELECT lower(trim(email)), 'Administrador de área', 3 FROM admin_area WHERE activo
                            UNION ALL
                            SELECT lower(trim(email)), 'Rol de bandeja', 3 FROM usuario_rol WHERE activo
                        ) t
                        WHERE e ~ '^[^\\s@;,]+@[^\\s@;,]+\\.[^\\s@;,]+$'
                        ORDER BY e, orden
                    ) u
                    ON CONFLICT (email) DO NOTHING
                    """)
                .update();
        if (nuevos > 0) {
            invalidar();
            log.info("Lista de acceso: {} correo(s) nuevo(s) de la fuente automática", nuevos);
        }
        return nuevos;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void alArrancar() {
        try {
            actualizarAutomaticos();
        } catch (Exception e) {
            log.error("No se pudo actualizar la lista de acceso al arrancar: {}", e.getMessage());
        }
    }

    /** Recoge a quien empezo a registrar desde la Power App y llego por la sincronizacion. */
    @Scheduled(fixedDelay = 600_000, initialDelay = 600_000)
    public void actualizarPeriodicamente() {
        try {
            actualizarAutomaticos();
        } catch (Exception e) {
            log.warn("No se pudo actualizar la lista de acceso: {}", e.getMessage());
        }
    }

    // ---------------------------------------------------------------------------------
    // Administracion
    // ---------------------------------------------------------------------------------

    public record Fila(String email, String tipo, String organizacion, String origen, boolean activo, String nota,
                       String creadoPor, OffsetDateTime creadoEn, String cambiadoPor, OffsetDateTime cambiadoEn,
                       String motivoCambio, String cuenta, Instant ultimoAcceso, OffsetDateTime ultimoEnlace,
                       String ultimoEnlaceResultado) {
    }

    public record Intento(String email, int veces, OffsetDateTime ultimo) {
    }

    public record CuentaSinAutorizar(String email, String cuenta, Instant ultimoAcceso) {
    }

    public record Panel(List<Fila> filas, List<Intento> intentos, List<CuentaSinAutorizar> cuentasSinAutorizar,
                        boolean cuentasDisponibles, String errorCuentas) {
    }

    /** Estado de la cuenta en palabras del panel. */
    static String estadoCuenta(CuentasFirebase.Cuenta c) {
        if (c == null) {
            return "SIN_CUENTA";
        }
        if (c.deshabilitada()) {
            return "DESHABILITADA";
        }
        if (!c.contrasenaDefinida() && c.ultimoAcceso() == null) {
            return "SIN_CONTRASENA";
        }
        if (!c.conSegundoFactor()) {
            return "SIN_SEGUNDO_FACTOR";
        }
        return "ACTIVA";
    }

    public Panel panel() {
        Map<String, CuentasFirebase.Cuenta> porCorreo = new HashMap<>();
        boolean disponibles = false;
        String error = null;
        CuentasFirebase cf = cuentas.getIfAvailable();
        if (cf != null && cf.operativo()) {
            try {
                cf.listar().forEach(c -> porCorreo.put(c.email(), c));
                disponibles = true;
            } catch (Exception e) {
                error = "No se pudo leer el estado de las cuentas: " + e.getMessage();
                log.warn(error);
            }
        } else {
            error = "El proveedor de identidad no está configurado en este entorno.";
        }

        final boolean leidas = disponibles;
        List<Fila> filas = jdbc.sql("""
                    SELECT a.*, s.creado_en AS ultimo_enlace, s.resultado AS ultimo_resultado
                      FROM acceso_autorizado a
                      LEFT JOIN LATERAL (SELECT creado_en, resultado FROM acceso_solicitud
                                          WHERE email = a.email ORDER BY creado_en DESC LIMIT 1) s ON TRUE
                     ORDER BY a.activo DESC, a.tipo DESC, a.email
                    """)
                .query((rs, n) -> {
                    String email = rs.getString("email");
                    CuentasFirebase.Cuenta c = porCorreo.get(email);
                    return new Fila(email, rs.getString("tipo"), rs.getString("organizacion"),
                            rs.getString("origen"), rs.getBoolean("activo"), rs.getString("nota"),
                            rs.getString("creado_por"), rs.getObject("creado_en", OffsetDateTime.class),
                            rs.getString("cambiado_por"), rs.getObject("cambiado_en", OffsetDateTime.class),
                            rs.getString("motivo_cambio"),
                            leidas ? estadoCuenta(c) : null,
                            c == null ? null : c.ultimoAcceso(),
                            rs.getObject("ultimo_enlace", OffsetDateTime.class), rs.getString("ultimo_resultado"));
                })
                .list();

        List<Intento> intentos = jdbc.sql("""
                    SELECT s.email, count(*) AS veces, max(s.creado_en) AS ultimo
                      FROM acceso_solicitud s
                     WHERE s.resultado = 'NO_AUTORIZADO' AND s.creado_en > NOW() - INTERVAL '30 days'
                       AND NOT EXISTS (SELECT 1 FROM acceso_autorizado a WHERE a.email = s.email AND a.activo)
                     GROUP BY s.email ORDER BY max(s.creado_en) DESC LIMIT 100
                    """)
                .query((rs, n) -> new Intento(rs.getString("email"), rs.getInt("veces"),
                        rs.getObject("ultimo", OffsetDateTime.class)))
                .list();

        List<CuentaSinAutorizar> sinAutorizar = new ArrayList<>();
        if (disponibles) {
            for (CuentasFirebase.Cuenta c : porCorreo.values()) {
                if (!c.email().isBlank() && autorizacion(c.email()).isEmpty()) {
                    sinAutorizar.add(new CuentaSinAutorizar(c.email(), estadoCuenta(c), c.ultimoAcceso()));
                }
            }
            sinAutorizar.sort((x, y) -> x.email().compareTo(y.email()));
        }
        return new Panel(filas, intentos, sinAutorizar, disponibles, error);
    }

    /**
     * Autoriza un correo, o cambia su tipo, agencia o nota si ya estaba (y lo reactiva).
     *
     * <p>Una agencia no puede tener roles: si el correo ya tiene alguno, hay que quitarlo antes.
     */
    @Transactional
    public void autorizar(String email, String tipo, String organizacion, String nota, String por) {
        String e = exigirFormato(email);
        Tipo t;
        try {
            t = Tipo.valueOf(tipo == null ? "" : tipo.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new ReglaNegocioException("tipo", "Indique si es personal interno o una agencia");
        }
        String org = organizacion == null || organizacion.isBlank() ? null : organizacion.trim();
        if (t == Tipo.AGENCIA && org == null) {
            throw new ReglaNegocioException("organizacion", "Indique el nombre de la agencia");
        }
        if (t == Tipo.AGENCIA && tieneRoles(e)) {
            throw new ReglaNegocioException("tipo",
                    "Ese correo tiene roles de bandeja o de administración. Una agencia no puede tenerlos: quítelos antes.");
        }
        jdbc.sql("""
                    INSERT INTO acceso_autorizado (email, tipo, organizacion, origen, nota, creado_por)
                    VALUES (:email, :tipo, :org, 'MANUAL', :nota, :por)
                    ON CONFLICT (email) DO UPDATE SET
                        tipo = EXCLUDED.tipo, organizacion = EXCLUDED.organizacion,
                        nota = coalesce(EXCLUDED.nota, acceso_autorizado.nota),
                        cambiado_por = :por, cambiado_en = NOW(),
                        motivo_cambio = CASE WHEN acceso_autorizado.activo THEN 'Editado' ELSE 'Reactivado al autorizar' END,
                        activo = TRUE
                    """)
                .param("email", e)
                .param("tipo", t.name())
                .param("org", t == Tipo.AGENCIA ? org : null)
                .param("nota", nota == null || nota.isBlank() ? null : nota.trim())
                .param("por", por)
                .update();
        invalidar();
        audit.ok(por, "ACCESO_AUTORIZAR", e, Map.of("tipo", t.name(), "organizacion", org == null ? "" : org));
    }

    @Transactional
    public void desactivar(String email, String motivo, String por) {
        String e = exigirFormato(email);
        if (e.equalsIgnoreCase(por)) {
            throw new ReglaNegocioException("No puede quitarse el acceso a sí mismo.");
        }
        if (esAdminDeArranque(e)) {
            throw new ReglaNegocioException("Ese correo es administrador de la configuración del servidor y entra siempre.");
        }
        if (motivo == null || motivo.trim().length() < 5) {
            throw new ReglaNegocioException("motivo", "Indique el motivo (al menos 5 caracteres)");
        }
        int n = jdbc.sql("""
                    UPDATE acceso_autorizado SET activo = FALSE, cambiado_por = :por, cambiado_en = NOW(),
                           motivo_cambio = :motivo
                     WHERE email = :email AND activo
                    """)
                .param("email", e).param("por", por).param("motivo", motivo.trim())
                .update();
        if (n == 0) {
            throw new ReglaNegocioException("Ese correo no tiene acceso activo");
        }
        invalidar();
        CuentasFirebase cf = cuentas.getIfAvailable();
        if (cf != null && cf.operativo()) {
            cf.cerrarSesiones(e);
        }
        audit.ok(por, "ACCESO_DESACTIVAR", e, Map.of("motivo", motivo.trim()));
    }

    @Transactional
    public void reactivar(String email, String por) {
        String e = exigirFormato(email);
        int n = jdbc.sql("""
                    UPDATE acceso_autorizado SET activo = TRUE, cambiado_por = :por, cambiado_en = NOW(),
                           motivo_cambio = 'Reactivado'
                     WHERE email = :email AND NOT activo
                    """)
                .param("email", e).param("por", por)
                .update();
        if (n == 0) {
            throw new ReglaNegocioException("Ese correo no está desactivado");
        }
        invalidar();
        audit.ok(por, "ACCESO_REACTIVAR", e, Map.of());
    }

    public void restablecerSegundoFactor(String email, String por) {
        String e = exigirFormato(email);
        CuentasFirebase cf = exigirCuentas();
        try {
            if (!cf.quitarSegundoFactor(e)) {
                throw new ReglaNegocioException("Ese correo todavía no tiene cuenta");
            }
        } catch (ReglaNegocioException ex) {
            throw ex;
        } catch (Exception ex) {
            log.error("No se pudo restablecer el segundo factor de {}: {}", e, ex.getMessage());
            throw new ReglaNegocioException("No se pudo restablecer el segundo factor. Inténtelo de nuevo.");
        }
        audit.ok(por, "ACCESO_RESTABLECER_2FA", e, Map.of());
    }

    private boolean tieneRoles(String email) {
        Integer n = jdbc.sql("""
                    SELECT (SELECT count(*) FROM usuario_rol WHERE email = :e AND activo)
                         + (SELECT count(*) FROM admin_area WHERE email = :e AND activo)
                         + (SELECT count(*) FROM admin_general WHERE email = :e AND activo)
                    """)
                .param("e", email).query(Integer.class).single();
        return (n != null && n > 0) || esAdminDeArranque(email);
    }

    // ---------------------------------------------------------------------------------
    // Enlace para definir la contrasena
    // ---------------------------------------------------------------------------------

    /**
     * Lo pide la propia persona desde la pantalla de acceso. Responde siempre igual y trabaja
     * despues de responder: ni el mensaje ni el tiempo de respuesta dicen si el correo esta en la
     * lista.
     */
    public void solicitarEnlace(String email, String ip) {
        String e = normalizar(email);
        if (!FORMATO.matcher(e).matches() || e.length() > 254) {
            return;
        }
        long id = registrarSolicitud(e, ip, null);
        ejecutor.submit(() -> procesar(id, e, false));
    }

    /** Lo envia un administrador desde el panel. Sin limite de frecuencia y con el resultado a la vista. */
    public String enviarEnlaceDesdePanel(String email, String por) {
        String e = exigirFormato(email);
        if (autorizacion(e).isEmpty()) {
            throw new ReglaNegocioException("Ese correo no está autorizado o está desactivado");
        }
        long id = registrarSolicitud(e, null, por);
        String resultado = procesar(id, e, true);
        if (!"ENVIADO".equals(resultado)) {
            throw new ReglaNegocioException("No se pudo enviar el enlace. Revise el registro del servidor.");
        }
        audit.ok(por, "ACCESO_ENLACE_PANEL", e, Map.of());
        return resultado;
    }

    private long registrarSolicitud(String email, String ip, String por) {
        return jdbc.sql("""
                    INSERT INTO acceso_solicitud (email, ip, resultado, pedido_por)
                    VALUES (:email, :ip, 'PENDIENTE', :por) RETURNING id
                    """)
                .param("email", email).param("ip", ip).param("por", por)
                .query(Long.class).single();
    }

    String procesar(long id, String email, boolean desdePanel) {
        String resultado;
        Boolean nueva = null;
        String detalle = null;
        try {
            if (autorizacion(email).isEmpty()) {
                resultado = "NO_AUTORIZADO";
                audit.denegado(null, "ACCESO_ENLACE", email, Map.of("motivo", "no está en la lista"));
            } else if (!desdePanel && superaLimite(email, id)) {
                resultado = "LIMITE";
            } else {
                CuentasFirebase.Enlace enlace = exigirCuentas().prepararEnlace(email);
                correo.enlaceAcceso(email, enlace.codigo(), enlace.cuentaNueva());
                nueva = enlace.cuentaNueva();
                resultado = "ENVIADO";
                log.info("Enlace de acceso enviado a {} ({})", email, nueva ? "cuenta nueva" : "cuenta existente");
            }
        } catch (Exception e) {
            resultado = "FALLO";
            detalle = e.getClass().getSimpleName() + ": " + e.getMessage();
            log.error("No se pudo preparar o enviar el enlace de acceso a {}: {}", email, detalle);
        }
        jdbc.sql("UPDATE acceso_solicitud SET resultado = :r, cuenta_nueva = :n, detalle = :d WHERE id = :id")
                .param("r", resultado).param("n", nueva)
                .param("d", detalle == null ? null : detalle.substring(0, Math.min(detalle.length(), 500)))
                .param("id", id)
                .update();
        return resultado;
    }

    private boolean superaLimite(String email, long idActual) {
        Integer ultimoMinuto = jdbc.sql("""
                    SELECT count(*) FROM acceso_solicitud WHERE email = :e AND id <> :id AND resultado = 'ENVIADO'
                       AND creado_en > NOW() - make_interval(secs => :s)
                    """)
                .param("e", email).param("id", idActual).param("s", SEGUNDOS_ENTRE_ENLACES)
                .query(Integer.class).single();
        Integer hoy = jdbc.sql("""
                    SELECT count(*) FROM acceso_solicitud WHERE email = :e AND id <> :id AND resultado = 'ENVIADO'
                       AND pedido_por IS NULL AND creado_en > NOW() - INTERVAL '1 day'
                    """)
                .param("e", email).param("id", idActual)
                .query(Integer.class).single();
        return (ultimoMinuto != null && ultimoMinuto > 0) || (hoy != null && hoy >= ENLACES_POR_DIA);
    }

    private CuentasFirebase exigirCuentas() {
        CuentasFirebase cf = cuentas.getIfAvailable();
        if (cf == null || !cf.operativo()) {
            throw new ReglaNegocioException("El proveedor de identidad no está configurado en este entorno");
        }
        return cf;
    }

    static String normalizar(String email) {
        return email == null ? "" : email.trim().toLowerCase(Locale.ROOT);
    }

    static boolean formatoValido(String email) {
        return FORMATO.matcher(normalizar(email)).matches();
    }

    private static String exigirFormato(String email) {
        String e = normalizar(email);
        if (!FORMATO.matcher(e).matches() || e.length() > 254) {
            throw new ReglaNegocioException("email", "Indique un correo válido");
        }
        return e;
    }
}
