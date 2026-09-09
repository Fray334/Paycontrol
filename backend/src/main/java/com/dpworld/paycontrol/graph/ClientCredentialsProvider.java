package com.dpworld.paycontrol.graph;

import com.dpworld.paycontrol.config.PaycontrolProperties;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;

/**
 * La aplicacion se autentica como si misma con client_id + client_secret.
 *
 * <p>Es el modo destinado a produccion: no depende de la sesion de ninguna persona, no
 * caduca por inactividad y permite acotar el acceso con Sites.Selected sobre exactamente
 * las dos listas implicadas. Requiere una App Registration propia en Entra ID.
 */
@Component
@ConditionalOnProperty(name = "paycontrol.graph.credential-mode", havingValue = "CLIENT_CREDENTIALS")
public class ClientCredentialsProvider implements MicrosoftTokenProvider {

    private static final Logger log = LoggerFactory.getLogger(ClientCredentialsProvider.class);
    private static final long MARGEN_SEGUNDOS = 120;

    private final PaycontrolProperties props;
    private final RestClient http;
    private final Map<TokenAudience, CachedToken> cache = new ConcurrentHashMap<>();
    private final Map<TokenAudience, ReentrantLock> locks = new ConcurrentHashMap<>();

    private record CachedToken(String value, Instant expiraEn) {
        boolean vigente() {
            return Instant.now().isBefore(expiraEn);
        }
    }

    public ClientCredentialsProvider(PaycontrolProperties props, RestClient.Builder builder) {
        this.props = props;
        this.http = builder.build();
        Objects.requireNonNull(props.graph().clientCredential(),
                "paycontrol.graph.client-credential es obligatorio en modo CLIENT_CREDENTIALS");
    }

    @Override
    public String token(TokenAudience audience) {
        CachedToken cached = cache.get(audience);
        if (cached != null && cached.vigente()) {
            return cached.value();
        }
        ReentrantLock lock = locks.computeIfAbsent(audience, a -> new ReentrantLock());
        lock.lock();
        try {
            CachedToken second = cache.get(audience);
            if (second != null && second.vigente()) {
                return second.value();
            }
            return solicitar(audience);
        } finally {
            lock.unlock();
        }
    }

    private String solicitar(TokenAudience audience) {
        PaycontrolProperties.Graph.ClientCredential cfg = props.graph().clientCredential();

        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("client_id", cfg.clientId());
        form.add("client_secret", cfg.clientSecret());
        form.add("grant_type", "client_credentials");
        form.add("scope", scopeDe(audience));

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
            throw new GraphException("Fallo la obtencion del token de aplicacion para " + audience, 401, e);
        }

        if (respuesta == null || !respuesta.hasNonNull("access_token")) {
            throw new GraphException("Entra no devolvio access_token para " + audience, 401, null);
        }

        String accessToken = respuesta.get("access_token").asText();
        long expiresIn = respuesta.path("expires_in").asLong(3600);
        cache.put(audience, new CachedToken(accessToken,
                Instant.now().plusSeconds(Math.max(60, expiresIn - MARGEN_SEGUNDOS))));
        log.debug("Token de aplicacion obtenido para {} (vigencia {} s)", audience, expiresIn);
        return accessToken;
    }

    /**
     * En client credentials el scope siempre es {@code <recurso>/.default}; los permisos
     * efectivos son los concedidos a la aplicacion en el consentimiento del administrador.
     */
    private String scopeDe(TokenAudience audience) {
        Map<String, PaycontrolProperties.Graph.RefreshTokenCredential> configurados =
                props.graph().refreshTokens();
        if (configurados != null) {
            var cfg = configurados.get(audience.name().toLowerCase(java.util.Locale.ROOT));
            if (cfg != null && cfg.scope() != null && cfg.scope().endsWith("/.default")) {
                return cfg.scope();
            }
        }
        return switch (audience) {
            case SHAREPOINT -> deriveSharePointResource() + "/.default";
            case GRAPH, MAIL -> "https://graph.microsoft.com/.default";
        };
    }

    private String deriveSharePointResource() {
        String webUrl = props.graph().sites().anticiposWebUrl();
        try {
            java.net.URI uri = java.net.URI.create(webUrl);
            return uri.getScheme() + "://" + uri.getHost();
        } catch (Exception e) {
            throw new GraphException("No se pudo derivar el recurso de SharePoint desde " + webUrl, e);
        }
    }

    @Override
    public void invalidate(TokenAudience audience) {
        cache.remove(audience);
    }

    @Override
    public String mode() {
        return "CLIENT_CREDENTIALS";
    }
}
