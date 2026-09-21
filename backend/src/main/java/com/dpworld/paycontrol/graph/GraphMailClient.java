package com.dpworld.paycontrol.graph;

import com.dpworld.paycontrol.config.PaycontrolProperties;
import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * Envio de correo por Microsoft Graph ({@code sendMail}).
 *
 * <p>Sustituye a la accion "Send an email (V2)" de los flujos. El destinatario nunca se
 * toma de la peticion HTTP: procede del token del usuario o de configuracion, de modo que
 * la aplicacion no puede convertirse en un relay de correo para terceros.
 */
@Component
public class GraphMailClient {

    private static final Logger log = LoggerFactory.getLogger(GraphMailClient.class);

    private final GraphHttp http;
    private final PaycontrolProperties props;

    public GraphMailClient(GraphHttp http, PaycontrolProperties props) {
        this.http = http;
        this.props = props;
    }

    /**
     * @param contentId si no es nulo, el adjunto va incrustado en el cuerpo y se referencia con
     *                  {@code <img src="cid:ese-id">}. Es la unica forma de que una imagen se vea
     *                  en Outlook sin que el lector tenga que autorizar la descarga de imagenes
     *                  externas, y de que siga viendose si el sitio que la aloja desaparece.
     */
    public record Adjunto(String nombre, String contentType, byte[] contenido, String contentId) {

        public Adjunto(String nombre, String contentType, byte[] contenido) {
            this(nombre, contentType, contenido, null);
        }

        public boolean enLinea() {
            return contentId != null && !contentId.isBlank();
        }
    }

    public void enviar(List<String> para, List<String> copia, String asunto, String cuerpoHtml) {
        enviar(para, copia, asunto, cuerpoHtml, List.of());
    }

    public void enviar(List<String> para, List<String> copia, String asunto, String cuerpoHtml,
                       List<Adjunto> adjuntos) {

        PaycontrolProperties.Graph.Mail cfg = props.graph().mail();
        if (cfg != null && !cfg.habilitado()) {
            log.info("Envio de correo deshabilitado por configuracion; asunto: {}", asunto);
            return;
        }

        List<Map<String, Object>> destinatarios = direcciones(para);
        if (destinatarios.isEmpty()) {
            log.warn("Correo sin destinatarios validos; no se envia. Asunto: {}", asunto);
            return;
        }

        LinkedHashSet<String> cc = new LinkedHashSet<>();
        if (copia != null) {
            cc.addAll(copia);
        }
        if (cfg != null && cfg.copiaFija() != null) {
            cc.addAll(cfg.copiaFija());
        }

        Map<String, Object> mensaje = new LinkedHashMap<>();
        mensaje.put("subject", asunto);
        mensaje.put("body", Map.of("contentType", "HTML", "content", cuerpoHtml));
        mensaje.put("toRecipients", destinatarios);
        if (!cc.isEmpty()) {
            mensaje.put("ccRecipients", direcciones(new ArrayList<>(cc)));
        }
        if (adjuntos != null && !adjuntos.isEmpty()) {
            List<Map<String, Object>> lista = new ArrayList<>();
            for (Adjunto a : adjuntos) {
                Map<String, Object> adjunto = new LinkedHashMap<>();
                adjunto.put("@odata.type", "#microsoft.graph.fileAttachment");
                adjunto.put("name", a.nombre());
                adjunto.put("contentType", a.contentType() == null ? "application/octet-stream" : a.contentType());
                adjunto.put("contentBytes", java.util.Base64.getEncoder().encodeToString(a.contenido()));
                if (a.enLinea()) {
                    adjunto.put("isInline", true);
                    adjunto.put("contentId", a.contentId());
                }
                lista.add(adjunto);
            }
            mensaje.put("attachments", lista);
        }

        Map<String, Object> cuerpo = Map.of(
                "message", mensaje,
                "saveToSentItems", cfg == null || cfg.guardarEnEnviados());

        http.postSinRespuesta(urlSendMail(), cuerpo, TokenAudience.MAIL);
        log.info("Correo enviado a {} destinatario(s). Asunto: {}", destinatarios.size(), asunto);
    }

    private URI urlSendMail() {
        PaycontrolProperties.Graph.Mail cfg = props.graph().mail();
        UriComponentsBuilder b = UriComponentsBuilder.fromUriString(props.graph().graphBaseUrl());
        if (cfg != null && cfg.remitente() != null && !cfg.remitente().isBlank()) {
            b.pathSegment("users", cfg.remitente(), "sendMail");
        } else {
            // Solo valido con credenciales de usuario: en client credentials no hay "yo".
            b.pathSegment("me", "sendMail");
        }
        return b.build().toUri();
    }

    private static List<Map<String, Object>> direcciones(List<String> correos) {
        if (correos == null) {
            return List.of();
        }
        return correos.stream()
                .filter(c -> c != null && !c.isBlank())
                .map(String::trim)
                .filter(GraphMailClient::pareceCorreo)
                .distinct()
                .map(c -> Map.<String, Object>of("emailAddress", Map.of("address", c)))
                .toList();
    }

    private static boolean pareceCorreo(String valor) {
        int arroba = valor.indexOf('@');
        return arroba > 0 && arroba < valor.length() - 1 && !valor.contains(" ")
                && valor.indexOf('@', arroba + 1) < 0;
    }
}
