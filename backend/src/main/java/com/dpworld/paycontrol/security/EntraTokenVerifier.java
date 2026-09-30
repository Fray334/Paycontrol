package com.dpworld.paycontrol.security;

import com.dpworld.paycontrol.config.PaycontrolProperties;
import java.util.List;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtDecoders;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * Implementacion alternativa de {@link TokenVerifier} para Single Sign-On corporativo.
 *
 * <p>Se activa con {@code paycontrol.auth.provider=entra}. Migrar desde Firebase no requiere
 * tocar controladores ni servicios: solo cambia esta pieza.
 */
@Component
@ConditionalOnProperty(name = "paycontrol.auth.provider", havingValue = "entra")
public class EntraTokenVerifier implements TokenVerifier {

    private static final Logger log = LoggerFactory.getLogger(EntraTokenVerifier.class);

    private final JwtDecoder decoder;

    public EntraTokenVerifier(PaycontrolProperties props) {
        PaycontrolProperties.Auth.Entra cfg = Objects.requireNonNull(
                props.auth().entra(), "paycontrol.auth.entra no esta configurado");

        NimbusJwtDecoder nimbus = (NimbusJwtDecoder) JwtDecoders.fromIssuerLocation(cfg.issuerUri());
        OAuth2TokenValidator<Jwt> withIssuer = JwtValidators.createDefaultWithIssuer(cfg.issuerUri());
        nimbus.setJwtValidator(jwt -> {
            OAuth2TokenValidatorResult base = withIssuer.validate(jwt);
            if (base.hasErrors()) {
                return base;
            }
            if (StringUtils.hasText(cfg.audience()) && !jwt.getAudience().contains(cfg.audience())) {
                return OAuth2TokenValidatorResult.failure(
                        new org.springframework.security.oauth2.core.OAuth2Error(
                                "invalid_audience", "La audiencia del token no corresponde a esta aplicacion", null));
            }
            return OAuth2TokenValidatorResult.success();
        });

        this.decoder = nimbus;
        log.info("Verificador Entra ID inicializado para el emisor {}", cfg.issuerUri());
    }

    @Override
    public VerifiedIdentity verify(String rawToken) throws InvalidTokenException {
        try {
            Jwt jwt = decoder.decode(rawToken);
            String email = firstNonBlank(
                    jwt.getClaimAsString("preferred_username"),
                    jwt.getClaimAsString("email"),
                    jwt.getClaimAsString("upn"));
            String name = firstNonBlank(jwt.getClaimAsString("name"), email);
            return new VerifiedIdentity(
                    jwt.getSubject(),
                    email == null ? null : email.trim().toLowerCase(java.util.Locale.ROOT),
                    name,
                    true, // Entra no emite tokens para cuentas sin verificar.
                    multiFactorSatisfied(jwt),
                    jwt.getClaim("auth_time") instanceof Number n ? n.longValue() : null);
        } catch (JwtException e) {
            throw new InvalidTokenException("Token de Entra ID invalido", e);
        }
    }

    /**
     * Entra expone el metodo de autenticacion en el claim {@code amr}. La presencia de "mfa"
     * (o de un factor fuerte concreto) indica que la politica de segundo factor se cumplio.
     */
    private static boolean multiFactorSatisfied(Jwt jwt) {
        List<String> amr = jwt.getClaimAsStringList("amr");
        if (amr == null) {
            return false;
        }
        return amr.stream().anyMatch(v -> {
            String s = v.toLowerCase(java.util.Locale.ROOT);
            return s.equals("mfa") || s.equals("otp") || s.equals("fido") || s.equals("phr") || s.equals("phh");
        });
    }

    private static String firstNonBlank(String... values) {
        for (String v : values) {
            if (StringUtils.hasText(v)) {
                return v;
            }
        }
        return null;
    }

    @Override
    public String providerName() {
        return "entra";
    }
}
