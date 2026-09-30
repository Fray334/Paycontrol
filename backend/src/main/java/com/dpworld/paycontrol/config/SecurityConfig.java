package com.dpworld.paycontrol.config;

import com.dpworld.paycontrol.security.AuthTokenFilter;
import com.dpworld.paycontrol.security.RateLimitFilter;
import com.dpworld.paycontrol.security.RequestTraceFilter;
import java.util.List;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.authorization.AuthorizationManager;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.access.intercept.RequestAuthorizationContext;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

/**
 * Politica de seguridad HTTP.
 *
 * <p>Sobre CSRF: la API es puramente stateless y se autentica con {@code Authorization:
 * Bearer}. No existe cookie de sesion, por lo que el navegador no adjunta credenciales de
 * forma automatica y el vector CSRF no aplica. Si en el futuro se pasara a cookies, habria
 * que reactivar la proteccion.
 */
@Configuration
@EnableMethodSecurity
public class SecurityConfig {

    private static final org.slf4j.Logger log =
            org.slf4j.LoggerFactory.getLogger(SecurityConfig.class);

    private final PaycontrolProperties props;

    public SecurityConfig(PaycontrolProperties props) {
        this.props = props;
    }

    @Bean
    SecurityFilterChain filterChain(HttpSecurity http,
                                    AuthTokenFilter authTokenFilter,
                                    RateLimitFilter rateLimitFilter,
                                    RequestTraceFilter requestContextFilter) throws Exception {

        http
                .csrf(csrf -> csrf.disable())
                .cors(cors -> cors.configurationSource(corsConfigurationSource()))
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> {
                    auth.requestMatchers(HttpMethod.OPTIONS, "/**").permitAll()
                            .requestMatchers("/actuator/health", "/actuator/health/**").permitAll()
                            .requestMatchers("/api/v1/publico/**").permitAll();

                    // Puerta de arranque local. Se declara ANTES de la regla de admin para que
                    // tenga prioridad, y solo cuando esta explicitamente habilitada.
                    //
                    // Cubre diagnostico y sincronizacion porque ambos son necesarios para poner
                    // el sistema en marcha antes de que exista el proveedor de identidad, y
                    // ninguno escribe en SharePoint: leen de Graph y actualizan el espejo local.
                    if (props.diagnostico() != null && props.diagnostico().localSinAuth()) {
                        auth.requestMatchers("/api/v1/admin/diagnostico/**",
                                        "/api/v1/admin/sincronizacion/**")
                                .access(soloDesdeLaMaquinaLocal());
                    }

                    auth.requestMatchers("/api/v1/admin/**").hasRole("ADMIN")
                            .anyRequest().authenticated();
                })
                .exceptionHandling(e -> e
                        .authenticationEntryPoint((req, res, ex) -> {
                            // El motivo lo deja AuthTokenFilter. Permite que el cliente
                            // distinga "inscriba su segundo factor" de "su cuenta no esta
                            // autorizada", que exigen acciones opuestas del usuario.
                            Object motivo = req.getAttribute(AuthTokenFilter.ATRIBUTO_MOTIVO);
                            String codigo = motivo instanceof String s ? s : "sin_credenciales";
                            res.setStatus(401);
                            res.setContentType("application/json;charset=UTF-8");
                            res.getWriter().write(String.format(
                                    "{\"error\":\"no_autenticado\",\"motivo\":\"%s\",\"mensaje\":\"%s\"}",
                                    codigo, mensajeDe(codigo)));
                        })
                        .accessDeniedHandler((req, res, ex) -> {
                            res.setStatus(403);
                            res.setContentType("application/json;charset=UTF-8");
                            res.getWriter().write(
                                    "{\"error\":\"sin_permiso\",\"mensaje\":\"No tiene permisos para esta operacion\"}");
                        }))
                .headers(headers -> headers
                        .contentTypeOptions(c -> {
                        })
                        .frameOptions(f -> f.deny())
                        .referrerPolicy(r -> r.policy(ReferrerPolicyHeaderWriter.ReferrerPolicy.NO_REFERRER))
                        .httpStrictTransportSecurity(h -> h
                                .includeSubDomains(true)
                                .maxAgeInSeconds(31_536_000))
                        .permissionsPolicyHeader(p -> p.policy(
                                "geolocation=(), microphone=(), camera=(), payment=(), usb=()"))
                        .contentSecurityPolicy(csp -> csp.policyDirectives(
                                "default-src 'none'; frame-ancestors 'none'; base-uri 'none'")))
                // Orden deliberado: primero se traza la peticion, despues se aplica el limite
                // por IP (para que un atacante sin credenciales ya quede frenado) y solo
                // entonces se intenta autenticar.
                .addFilterBefore(requestContextFilter, UsernamePasswordAuthenticationFilter.class)
                .addFilterAfter(rateLimitFilter, RequestTraceFilter.class)
                .addFilterAfter(authTokenFilter, RateLimitFilter.class);

        return http.build();
    }

    /** Mensaje para el usuario final segun el motivo del rechazo. */
    private static String mensajeDe(String motivo) {
        return switch (motivo) {
            case AuthTokenFilter.MOTIVO_MFA_REQUERIDO ->
                    "Debe configurar y usar su segundo factor de autenticacion.";
            case AuthTokenFilter.MOTIVO_HUMANO_NO_VERIFICADO ->
                    "Falta la verificacion antibot de esta sesion.";
            case AuthTokenFilter.MOTIVO_TOKEN_REVOCADO ->
                    "Su sesion fue cerrada por seguridad. Vuelva a iniciar sesion.";
            case AuthTokenFilter.MOTIVO_EMAIL_NO_VERIFICADO ->
                    "Su correo no esta verificado. Contacte al administrador.";
            case AuthTokenFilter.MOTIVO_NO_AUTORIZADO, AuthTokenFilter.MOTIVO_SIN_EMAIL ->
                    "Su correo no tiene acceso a PayControl. Si deberia tenerlo, contacte al administrador.";
            default -> "Sesion invalida o expirada.";
        };
    }

    /**
     * Autoriza solo si la conexion procede de la propia maquina.
     *
     * <p>Se usa {@code getRemoteAddr()}, la direccion real del socket, y NO las cabeceras
     * {@code X-Forwarded-For} o {@code CF-Connecting-IP}: esas las controla quien envia la
     * peticion y bastaria falsificarlas para saltarse la restriccion.
     */
    private static AuthorizationManager<RequestAuthorizationContext> soloDesdeLaMaquinaLocal() {
        return (authentication, contexto) -> {
            String origen = contexto.getRequest().getRemoteAddr();
            boolean local = "127.0.0.1".equals(origen) || "0:0:0:0:0:0:0:1".equals(origen)
                    || "::1".equals(origen);
            if (!local) {
                log.warn("Intento de acceso al diagnostico desde {} (solo se admite localmente)", origen);
            }
            return new AuthorizationDecision(local);
        };
    }

    @Bean
    CorsConfigurationSource corsConfigurationSource() {
        CorsConfiguration config = new CorsConfiguration();
        // Lista blanca explicita: nunca '*', porque la API responde datos por usuario.
        config.setAllowedOrigins(props.cors().allowedOrigins());
        config.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
        config.setAllowedHeaders(List.of("Authorization", "Content-Type", "X-Turnstile-Token",
                "X-Idempotency-Key", "X-Request-Id"));
        config.setExposedHeaders(List.of("X-Request-Id"));
        config.setAllowCredentials(false);
        config.setMaxAge(3600L);

        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/api/**", config);
        return source;
    }
}
