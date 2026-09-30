package com.dpworld.paycontrol.security;

import com.dpworld.paycontrol.config.PaycontrolProperties;
import com.dpworld.paycontrol.service.AccesoService;
import com.dpworld.paycontrol.service.IdentidadService;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.WebAuthenticationDetailsSource;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Traduce el token del proveedor de identidad en una autenticacion de Spring Security.
 *
 * <p>Aplica tres controles antes de admitir al usuario, en este orden:
 * correo en la lista de acceso, correo verificado y segundo factor satisfecho.
 * Un fallo en cualquiera de ellos deja la peticion sin autenticar y la cadena responde 401.
 */
@Component
public class AuthTokenFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(AuthTokenFilter.class);
    private static final String BEARER = "Bearer ";

    /**
     * Atributo con el motivo del rechazo, que lee el punto de entrada para construir la
     * respuesta. Sin el, todos los 401 son indistinguibles y el cliente no puede reaccionar:
     * "inscriba su segundo factor" y "su dominio no esta autorizado" exigen acciones
     * opuestas del usuario.
     */
    public static final String ATRIBUTO_MOTIVO = "paycontrol.motivoRechazo";

    public static final String MOTIVO_TOKEN_INVALIDO = "token_invalido";
    public static final String MOTIVO_TOKEN_REVOCADO = "token_revocado";
    public static final String MOTIVO_SIN_EMAIL = "sin_email";
    /** La sesion no paso Turnstile al entrar. El cliente lo verifica sin molestar y reintenta. */
    public static final String MOTIVO_HUMANO_NO_VERIFICADO = "humano_no_verificado";

    /** Unica ruta que se sirve con la sesion sin verificar: la que la verifica. */
    public static final String RUTA_VERIFICAR = "/api/v1/sesion/verificar";

    /** Instante del inicio de sesion del token, para que el controlador sepa que sesion verifica. */
    public static final String ATRIBUTO_AUTH_TIME = "paycontrol.authTime";

    /** El correo no esta en la lista de acceso, o se desactivo. */
    public static final String MOTIVO_NO_AUTORIZADO = "no_autorizado";
    public static final String MOTIVO_EMAIL_NO_VERIFICADO = "email_no_verificado";
    public static final String MOTIVO_MFA_REQUERIDO = "mfa_requerido";

    private final TokenVerifier tokenVerifier;
    private final PaycontrolProperties props;
    private final AuditService audit;
    private final ObjectProvider<IdentidadService> identidad;
    private final ObjectProvider<AccesoService> acceso;
    private final ObjectProvider<SesionVerificadaService> sesiones;

    /**
     * @param identidad se inyecta de forma diferida porque este filtro se construye muy pronto
     *                  en el arranque; pedirlo como dependencia directa forzaria a crear media
     *                  capa de servicios antes de tiempo. Lo mismo {@code acceso}.
     */
    public AuthTokenFilter(TokenVerifier tokenVerifier, PaycontrolProperties props, AuditService audit,
                           ObjectProvider<IdentidadService> identidad, ObjectProvider<AccesoService> acceso,
                           ObjectProvider<SesionVerificadaService> sesiones) {
        this.tokenVerifier = tokenVerifier;
        this.props = props;
        this.audit = audit;
        this.identidad = identidad;
        this.acceso = acceso;
        this.sesiones = sesiones;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {

        String header = request.getHeader("Authorization");
        if (!StringUtils.hasText(header) || !header.startsWith(BEARER)) {
            chain.doFilter(request, response);
            return;
        }

        String rawToken = header.substring(BEARER.length()).trim();
        try {
            TokenVerifier.VerifiedIdentity identity = tokenVerifier.verify(rawToken);
            AuthenticatedUser user = authorize(identity, request);
            // Sesion que no paso Turnstile al entrar: se le niegan los datos, salvo la ruta que la
            // verifica. Asi, entrar a Firebase por fuera de la pantalla no sirve de nada.
            SesionVerificadaService sesiones = this.sesiones.getIfAvailable();
            if (user != null && sesiones != null && !RUTA_VERIFICAR.equals(request.getRequestURI())
                    && !sesiones.verificada(identity.subject(), identity.authTime())) {
                request.setAttribute(ATRIBUTO_MOTIVO, MOTIVO_HUMANO_NO_VERIFICADO);
                user = null;
            }
            request.setAttribute(ATRIBUTO_AUTH_TIME, identity.authTime());
            if (user != null) {
                var authentication = new UsernamePasswordAuthenticationToken(user, null, user.getAuthorities());
                authentication.setDetails(new WebAuthenticationDetailsSource().buildDetails(request));
                SecurityContextHolder.getContext().setAuthentication(authentication);
            }
        } catch (TokenVerifier.InvalidTokenException e) {
            // No se registra el token, solo el motivo. Evita filtrar credenciales al log.
            log.debug("Token rechazado: {}", e.getMessage());
            // Un token revocado se distingue del invalido: obliga a rehacer el acceso, no a
            // corregir nada de la cuenta. Firebase los revoca al inscribir un segundo factor
            // o al cambiar la contrasena.
            boolean revocado = String.valueOf(e.getMessage()).contains("REVOKED");
            request.setAttribute(ATRIBUTO_MOTIVO,
                    revocado ? MOTIVO_TOKEN_REVOCADO : MOTIVO_TOKEN_INVALIDO);
            audit.authFailure(ClientIp.of(request), MOTIVO_TOKEN_INVALIDO, e.getMessage());
        }

        chain.doFilter(request, response);
    }

    private AuthenticatedUser authorize(TokenVerifier.VerifiedIdentity identity, HttpServletRequest request) {
        String ip = ClientIp.of(request);

        if (!StringUtils.hasText(identity.email())) {
            request.setAttribute(ATRIBUTO_MOTIVO, MOTIVO_SIN_EMAIL);
            audit.authFailure(ip, MOTIVO_SIN_EMAIL, identity.subject());
            return null;
        }

        String email = identity.email().toLowerCase(Locale.ROOT);
        // Lista blanca por correo (F6): las agencias entran con correos de cualquier proveedor.
        // Sin el servicio (arranque a medias) solo entra el administrador de arranque.
        AccesoService lista = acceso.getIfAvailable();
        Optional<AccesoService.Autorizacion> autorizacion = lista != null
                ? lista.autorizacion(email)
                : (esAdminDeArranque(email) ? Optional.of(new AccesoService.Autorizacion(email, AccesoService.Tipo.INTERNO))
                                            : Optional.empty());
        if (autorizacion.isEmpty()) {
            request.setAttribute(ATRIBUTO_MOTIVO, MOTIVO_NO_AUTORIZADO);
            audit.authFailure(ip, MOTIVO_NO_AUTORIZADO, email);
            return null;
        }
        boolean agencia = autorizacion.get().esAgencia();

        if (props.auth().requireVerifiedEmail() && !identity.emailVerified()) {
            request.setAttribute(ATRIBUTO_MOTIVO, MOTIVO_EMAIL_NO_VERIFICADO);
            audit.authFailure(ip, MOTIVO_EMAIL_NO_VERIFICADO, email);
            return null;
        }

        if (props.auth().requireMfa() && !identity.mfaSatisfied()) {
            // No es un fallo de la cuenta: falta inscribir o usar el segundo factor. El
            // cliente lo distingue por este motivo y lleva a la pantalla de inscripcion.
            request.setAttribute(ATRIBUTO_MOTIVO, MOTIVO_MFA_REQUERIDO);
            audit.authFailure(ip, MOTIVO_MFA_REQUERIDO, email);
            return null;
        }

        Set<AuthenticatedUser.Role> roles = new java.util.LinkedHashSet<>();
        roles.add(AuthenticatedUser.Role.SOLICITANTE);
        // Una agencia es solo solicitante, tenga lo que tenga en las tablas de roles: el panel ya
        // impide concederselos, y esto cubre lo que se hubiera colado antes.
        if (!agencia && isAdmin(email)) {
            roles.add(AuthenticatedUser.Role.ADMIN);
        }
        // Roles del flujo documental. Se consultan aparte porque los concede un administrador
        // desde el panel, no la configuracion del servidor.
        IdentidadService servicio = identidad.getIfAvailable();
        if (servicio != null && !agencia) {
            roles.addAll(servicio.rolesDeFlujo(email));
        }

        return new AuthenticatedUser(
                identity.subject(),
                email,
                StringUtils.hasText(identity.displayName()) ? identity.displayName() : email,
                identity.emailVerified(),
                identity.mfaSatisfied(),
                roles);
    }

    /**
     * El rol sale de dos sitios: {@code ADMIN_EMAILS} (administrador de arranque, no revocable)
     * y la tabla {@code admin_general}. Nunca de un campo enviado por el cliente.
     */
    private boolean isAdmin(String email) {
        IdentidadService servicio = identidad.getIfAvailable();
        if (servicio != null) {
            return servicio.esAdminGeneral(email);
        }
        // Antes de que el contexto este completo solo se puede responder con la configuracion.
        return esAdminDeArranque(email);
    }

    private boolean esAdminDeArranque(String email) {
        List<String> admins = props.rules().adminEmails();
        return admins != null && admins.stream().anyMatch(a -> a.trim().equalsIgnoreCase(email));
    }
}
