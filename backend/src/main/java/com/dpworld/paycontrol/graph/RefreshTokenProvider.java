package com.dpworld.paycontrol.graph;

import com.dpworld.paycontrol.config.PaycontrolProperties;
import com.dpworld.paycontrol.domain.MsCredential;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;

/**
 * Canjea refresh tokens de usuario por access tokens.
 *
 * <p>Detalle critico: Entra ID emite un refresh token NUEVO en cada canje e invalida el
 * anterior. Si no se persiste el reemplazo, la siguiente renovacion falla y la integracion
 * se cae en silencio. La persistencia se delega en {@link MsCredentialStore}.
 */
@Component
@ConditionalOnProperty(name = "paycontrol.graph.credential-mode", havingValue = "REFRESH_TOKEN",
        matchIfMissing = true)
public class RefreshTokenProvider implements MicrosoftTokenProvider {

    private static final Logger log = LoggerFactory.getLogger(RefreshTokenProvider.class);

    /** Margen antes del vencimiento real, para no usar un token que caduca en pleno viaje. */
    private static final long MARGEN_SEGUNDOS = 120;

    private final PaycontrolProperties props;
    private final MsCredentialStore credenciales;
    private final RestClient http;

    private final Map<TokenAudience, CachedToken> cache = new ConcurrentHashMap<>();
    private final Map<TokenAudience, ReentrantLock> locks = new ConcurrentHashMap<>();

    private record CachedToken(String value, Instant expiraEn) {
        boolean vigente() {
            return Instant.now().isBefore(expiraEn);
        }
    }

    public RefreshTokenProvider(PaycontrolProperties props,
                                MsCredentialStore credenciales,
                                RestClient.Builder builder) {
        this.props = props;
        this.credenciales = credenciales;
        this.http = builder.build();
    }

    @Override
    public String token(TokenAudience audience) {
        CachedToken cached = cache.get(audience);
        if (cached != null && cached.vigente()) {
            return cached.value();
        }

        // Un unico hilo renueva por audiencia; el resto espera y reutiliza el resultado.
        ReentrantLock lock = locks.computeIfAbsent(audience, a -> new ReentrantLock());
        lock.lock();
        try {
            CachedToken second = cache.get(audience);
            if (second != null && second.vigente()) {
                return second.value();
            }
            return renovar(audience);
        } finally {
            lock.unlock();
        }
    }

    private String renovar(TokenAudience audience) {
        MsCredential credencial = credenciales.cargarOSembrar(audience);

        if (!StringUtils.hasText(credencial.getRefreshToken())) {
            throw new GraphException("No hay refresh token para la audiencia " + audience
                    + ". Rellene " + audience.variableDeEntorno() + " en .env y reinicie.");
        }

        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("client_id", credencial.getClientId());
        form.add("grant_type", "refresh_token");
        form.add("scope", credencial.getScope());
        form.add("refresh_token", credencial.getRefreshToken());

        String url = props.graph().loginHost() + "/" + props.graph().tenant() + "/oauth2/v2.0/token";

        JsonNode respuesta;
        try {
            respuesta = http.post()
                    .uri(url)
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .body(form)
                    .retrieve()
                    .body(JsonNode.class);
        } catch (Exception e) {
            credenciales.registrarError(audience, e.getMessage());
            throw new GraphException("Fallo la renovacion del token para " + audience, 401, e);
        }

        if (respuesta == null || !respuesta.hasNonNull("access_token")) {
            credenciales.registrarError(audience, "respuesta sin access_token");
            throw new GraphException("Entra no devolvio access_token para " + audience, 401, null);
        }

        String accessToken = respuesta.get("access_token").asText();
        long expiresIn = respuesta.path("expires_in").asLong(3600);
        cache.put(audience, new CachedToken(accessToken,
                Instant.now().plusSeconds(Math.max(60, expiresIn - MARGEN_SEGUNDOS))));

        if (respuesta.hasNonNull("refresh_token")) {
            String nuevo = respuesta.get("refresh_token").asText();
            if (!nuevo.equals(credencial.getRefreshToken())) {
                credenciales.rotar(audience, nuevo);
            }
        }

        log.debug("Token renovado para {} (vigencia {} s)", audience, expiresIn);
        return accessToken;
    }

    @Override
    public void invalidate(TokenAudience audience) {
        cache.remove(audience);
    }

    @Override
    public String mode() {
        return "REFRESH_TOKEN";
    }
}
