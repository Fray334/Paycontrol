package com.dpworld.paycontrol.graph;

import com.fasterxml.jackson.databind.JsonNode;
import java.net.URI;
import java.time.Duration;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

/**
 * Capa comun para hablar con Microsoft: adjunta el token correcto, reintenta lo que merece
 * reintentarse y traduce los errores a {@link GraphException}.
 *
 * <p>Dos comportamientos concretos justifican esta clase:
 * <ul>
 *   <li>Ante un 401 se invalida el token cacheado y se repite una sola vez. Cubre el caso de
 *       un token revocado antes de su vencimiento nominal.</li>
 *   <li>Ante 429 o 503 se respeta la cabecera {@code Retry-After}. SharePoint limita por
 *       inquilino y saltarse esa espera solo prolonga el bloqueo.</li>
 * </ul>
 */
@Component
public class GraphHttp {

    private static final Logger log = LoggerFactory.getLogger(GraphHttp.class);
    private static final int MAX_INTENTOS = 4;

    private final RestClient http;
    private final MicrosoftTokenProvider tokenProvider;

    public GraphHttp(RestClient.Builder builder, MicrosoftTokenProvider tokenProvider) {
        this.http = builder.build();
        this.tokenProvider = tokenProvider;
    }

    public RestClient client() {
        return http;
    }

    public String token(TokenAudience audience) {
        return tokenProvider.token(audience);
    }

    // Las URLs llegan ya construidas y codificadas como java.net.URI. Pasarlas como String
    // haria que RestClient las tratase como plantilla y volviese a codificarlas, lo que
    // rompe el site id compuesto de Graph (contiene comas) y los valores de $filter.

    public JsonNode get(URI url, TokenAudience audience) {
        return ejecutar(audience, token -> http.get()
                .uri(url)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .accept(MediaType.APPLICATION_JSON)
                .retrieve()
                .body(JsonNode.class));
    }

    public JsonNode post(URI url, Object body, TokenAudience audience) {
        return ejecutar(audience, token -> http.post()
                .uri(url)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_JSON)
                .body(body)
                .retrieve()
                .body(JsonNode.class));
    }

    /**
     * GET con cabeceras adicionales. Lo necesita la API de libros de Excel, que identifica la
     * sesion abierta con la cabecera {@code workbook-session-id}.
     */
    public JsonNode get(URI url, TokenAudience audience, Map<String, String> cabeceras) {
        return ejecutar(audience, token -> http.get()
                .uri(url)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .headers(h -> cabeceras.forEach(h::set))
                .accept(MediaType.APPLICATION_JSON)
                .retrieve()
                .body(JsonNode.class));
    }

    /** POST con cabeceras adicionales; ver {@link #get(URI, TokenAudience, Map)}. */
    public JsonNode post(URI url, Object body, TokenAudience audience, Map<String, String> cabeceras) {
        return ejecutar(audience, token -> http.post()
                .uri(url)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .headers(h -> cabeceras.forEach(h::set))
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_JSON)
                .body(body)
                .retrieve()
                .body(JsonNode.class));
    }

    public JsonNode patch(URI url, Object body, TokenAudience audience) {
        return ejecutar(audience, token -> http.patch()
                .uri(url)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_JSON)
                .body(body)
                .retrieve()
                .body(JsonNode.class));
    }

    /** Envio sin cuerpo de respuesta util (por ejemplo sendMail, que responde 202). */
    public void postSinRespuesta(URI url, Object body, TokenAudience audience) {
        ejecutar(audience, token -> {
            http.post()
                    .uri(url)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .toBodilessEntity();
            return null;
        });
    }

    /**
     * POST sin cuerpo alguno.
     *
     * <p>No vale pasar {@code null} a {@link #postSinRespuesta}: {@code RestClient.body(null)}
     * revienta con un NullPointerException dentro del propio cliente. Lo piden los metodos de
     * la REST clasica de SharePoint que se invocan por su nombre, como {@code deleteObject()}.
     */
    public void postVacio(URI url, TokenAudience audience) {
        ejecutar(audience, token -> {
            http.post()
                    .uri(url)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                    .header(HttpHeaders.ACCEPT, "application/json;odata=verbose")
                    .retrieve()
                    .toBodilessEntity();
            return null;
        });
    }

    /** Envio binario, usado por la API REST clasica de SharePoint para adjuntar archivos. */
    public JsonNode postBinary(URI url, byte[] contenido, TokenAudience audience) {
        return ejecutar(audience, token -> http.post()
                .uri(url)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .header(HttpHeaders.ACCEPT, "application/json;odata=verbose")
                .contentType(MediaType.APPLICATION_OCTET_STREAM)
                .body(contenido)
                .retrieve()
                .body(JsonNode.class));
    }

    /** Ejecuta la llamada aplicando renovacion de token y reintentos con espera creciente. */
    public <T> T ejecutar(TokenAudience audience, TokenFunction<T> accion) {
        RuntimeException ultimoError = null;
        boolean tokenRenovado = false;

        for (int intento = 1; intento <= MAX_INTENTOS; intento++) {
            try {
                return accion.apply(tokenProvider.token(audience));
            } catch (RestClientResponseException e) {
                int status = e.getStatusCode().value();
                ultimoError = traducir(e, status);

                if ((status == 401 || status == 403) && !tokenRenovado) {
                    log.info("Respuesta {} de Microsoft; se renueva el token de {} y se reintenta", status, audience);
                    tokenProvider.invalidate(audience);
                    tokenRenovado = true;
                    continue;
                }
                if (status == 429 || status == 503 || status == 504) {
                    esperar(retryAfter(e, intento));
                    continue;
                }
                throw ultimoError;
            } catch (GraphException e) {
                throw e;
            } catch (Exception e) {
                ultimoError = new GraphException("Fallo de red hablando con Microsoft: " + e.getMessage(), 0, e);
                esperar(Duration.ofMillis(400L * intento * intento));
            }
        }
        throw ultimoError != null ? ultimoError : new GraphException("Se agotaron los reintentos");
    }

    private GraphException traducir(RestClientResponseException e, int status) {
        String cuerpo = e.getResponseBodyAsString();
        String resumen = cuerpo.length() > 800 ? cuerpo.substring(0, 800) + "..." : cuerpo;
        return new GraphException("Microsoft respondio " + status + ": " + resumen, status, e);
    }

    private Duration retryAfter(RestClientResponseException e, int intento) {
        String header = e.getResponseHeaders() == null ? null : e.getResponseHeaders().getFirst("Retry-After");
        if (header != null) {
            try {
                return Duration.ofSeconds(Long.parseLong(header.trim()));
            } catch (NumberFormatException ignored) {
                // Cabecera en formato fecha: se cae al calculo exponencial.
            }
        }
        return Duration.ofMillis(500L * (1L << Math.min(intento, 5)));
    }

    private void esperar(Duration duracion) {
        try {
            Thread.sleep(Math.min(duracion.toMillis(), 30_000));
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            throw new GraphException("Espera interrumpida", ie);
        }
    }

    @FunctionalInterface
    public interface TokenFunction<T> {
        T apply(String token) throws Exception;
    }
}
