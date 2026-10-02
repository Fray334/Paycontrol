package com.dpworld.paycontrol.graph;

import com.dpworld.paycontrol.config.PaycontrolProperties;
import jakarta.mail.internet.MimeMessage;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Properties;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.util.StringUtils;

/**
 * Envio por SMTP (Amazon SES desde 03/10/2026, docs/correo-ses.md).
 *
 * <p>Existe porque el envio por Microsoft depende del token de una persona: el 01/10 su cuenta se
 * deshabilito y dejaron de salir los avisos. Lo construye y usa solo {@link GraphMailClient}, que
 * sigue siendo la unica puerta de salida del correo; asi el resto de la aplicacion no sabe por
 * donde sale.
 */
class SmtpMailSender {

    private final JavaMailSenderImpl sender;
    private final PaycontrolProperties.Graph.Mail.Smtp cfg;

    SmtpMailSender(PaycontrolProperties.Graph.Mail.Smtp cfg) {
        if (cfg == null || !StringUtils.hasText(cfg.host()) || !StringUtils.hasText(cfg.remitente())) {
            throw new IllegalStateException(
                    "MAIL_PROVIDER=SMTP necesita MAIL_SMTP_HOST y MAIL_REMITENTE (ver docs/correo-ses.md)");
        }
        this.cfg = cfg;
        JavaMailSenderImpl s = new JavaMailSenderImpl();
        s.setHost(cfg.host());
        s.setPort(cfg.puerto());
        s.setDefaultEncoding(StandardCharsets.UTF_8.name());
        Properties p = s.getJavaMailProperties();
        p.put("mail.transport.protocol", "smtp");
        boolean conUsuario = StringUtils.hasText(cfg.usuario());
        if (conUsuario) {
            s.setUsername(cfg.usuario());
            s.setPassword(cfg.clave());
        }
        p.put("mail.smtp.auth", String.valueOf(conUsuario));
        // Con SES el cifrado es obligatorio: la clave viaja en la conexion.
        p.put("mail.smtp.starttls.enable", String.valueOf(cfg.tls()));
        p.put("mail.smtp.starttls.required", String.valueOf(cfg.tls()));
        p.put("mail.smtp.connectiontimeout", "15000");
        p.put("mail.smtp.timeout", "30000");
        p.put("mail.smtp.writetimeout", "60000");
        this.sender = s;
    }

    String remitente() {
        return cfg.remitente().trim().toLowerCase(java.util.Locale.ROOT);
    }

    void enviar(List<String> para, List<String> copia, String asunto, String html,
                List<GraphMailClient.Adjunto> adjuntos) throws Exception {
        MimeMessage mensaje = sender.createMimeMessage();
        boolean multiparte = adjuntos != null && !adjuntos.isEmpty();
        // Siempre multiparte: el cuerpo va en HTML y en texto plano. Un correo solo-HTML puntua peor
        // en los filtros de spam, y las primeras pruebas desde el dominio nuevo ya caian ahi.
        MimeMessageHelper h = new MimeMessageHelper(mensaje, MimeMessageHelper.MULTIPART_MODE_MIXED_RELATED,
                StandardCharsets.UTF_8.name());
        h.setFrom(cfg.remitente(), cfg.remitenteNombre());
        h.setTo(para.toArray(String[]::new));
        if (copia != null && !copia.isEmpty()) {
            h.setCc(copia.toArray(String[]::new));
        }
        h.setSubject(asunto);
        h.setText(textoPlano(html), html);
        if (multiparte) {
            for (GraphMailClient.Adjunto a : adjuntos) {
                String tipo = a.contentType() == null ? "application/octet-stream" : a.contentType();
                // El nombre del recurso importa: sin el, algunos clientes muestran el adjunto como «noname».
                ByteArrayResource recurso = new ByteArrayResource(a.contenido()) {
                    @Override
                    public String getFilename() {
                        return a.nombre();
                    }
                };
                if (a.enLinea()) {
                    h.addInline(a.contentId(), recurso, tipo);
                } else {
                    h.addAttachment(a.nombre(), recurso, tipo);
                }
            }
        }
        sender.send(mensaje);
    }

    /**
     * Version en texto del cuerpo HTML: los bloques pasan a lineas, los enlaces conservan su
     * direccion y se quita lo que no se lee (estilos, el preheader oculto, las imagenes).
     */
    static String textoPlano(String html) {
        if (html == null) {
            return "";
        }
        String t = html.replaceAll("(?is)<(head|style|script)[^>]*>.*?</\\1>", " ")
                .replaceAll("(?is)<div[^>]*display:\\s*none[^>]*>.*?</div>", " ")
                .replaceAll("(?is)<a\\s[^>]*href=\"([^\"]+)\"[^>]*>(.*?)</a>", "$2 ($1)")
                .replaceAll("(?i)<br\\s*/?>", "\n")
                .replaceAll("(?i)</(p|div|tr|h[1-6]|li|table)>", "\n")
                .replaceAll("(?i)</t[dh]>", "  ")
                .replaceAll("(?s)<[^>]+>", "");
        t = org.springframework.web.util.HtmlUtils.htmlUnescape(t)
                .replace(' ', ' ')
                .replace('‑', '-');
        return t.replaceAll("[ \\t]+", " ")
                .replaceAll(" *\\n *", "\n")
                .replaceAll("\\n{3,}", "\n\n")
                .trim();
    }
}
