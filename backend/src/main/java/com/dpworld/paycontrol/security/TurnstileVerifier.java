package com.dpworld.paycontrol.security;

import com.dpworld.paycontrol.config.PaycontrolProperties;
import com.fasterxml.jackson.databind.JsonNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;

/**
 * Valida el token de Cloudflare Turnstile en las operaciones sensibles.
 *
 * <p>Responde a la recomendacion de "incluir mecanismos antifraude: CAPTCHA, deteccion de
 * bots". La validacion ocurre en el servidor: un token solo es valido una vez y contra el
 * secreto que nunca sale del backend.
 */
@Component
public class TurnstileVerifier {

    private static final Logger log = LoggerFactory.getLogger(TurnstileVerifier.class);

    private final PaycontrolProperties props;
    private final RestClient http;

    public TurnstileVerifier(PaycontrolProperties props, RestClient.Builder builder) {
        this.props = props;
        this.http = builder.build();
    }

    /** Excepcion dedicada para poder responder 400 con un mensaje claro al usuario. */
    public static class CaptchaInvalidoException extends RuntimeException {
        public CaptchaInvalidoException(String mensaje) {
            super(mensaje);
        }
    }

    public void exigir(String token, String ipRemota) {
        PaycontrolProperties.Turnstile cfg = props.turnstile();
        if (cfg == null || !cfg.enabled()) {
            return;
        }
        if (!StringUtils.hasText(cfg.secretKey())) {
            // Preferimos fallar antes que dar por buena una proteccion que no esta operativa.
            throw new IllegalStateException(
                    "Turnstile esta habilitado pero falta paycontrol.turnstile.secret-key");
        }
        if (!StringUtils.hasText(token)) {
            throw new CaptchaInvalidoException("Falta la verificacion antibot");
        }

        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("secret", cfg.secretKey());
        form.add("response", token);
        if (StringUtils.hasText(ipRemota)) {
            form.add("remoteip", ipRemota);
        }

        JsonNode respuesta;
        try {
            respuesta = http.post()
                    .uri(cfg.verifyUrl())
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .body(form)
                    .retrieve()
                    .body(JsonNode.class);
        } catch (Exception e) {
            // Cloudflare inalcanzable: se rechaza. Dejar pasar convertiria una caida de red
            // en una puerta abierta.
            log.warn("No se pudo verificar Turnstile: {}", e.getMessage());
            throw new CaptchaInvalidoException("No se pudo verificar la proteccion antibot");
        }

        boolean exito = respuesta != null && respuesta.path("success").asBoolean(false);
        if (!exito) {
            String codigos = respuesta == null ? "sin respuesta" : respuesta.path("error-codes").toString();
            log.info("Turnstile rechazo el token: {}", codigos);
            throw new CaptchaInvalidoException("La verificacion antibot no fue superada");
        }
    }
}
