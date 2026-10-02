package com.dpworld.paycontrol.graph;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.dpworld.paycontrol.config.PaycontrolProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Envio por SMTP (docs/correo-ses.md) contra un servidor de correo de pruebas (Mailpit), por el mismo
 * camino que usa la aplicacion: {@link GraphMailClient} con MAIL_PROVIDER=SMTP.
 */
@Testcontainers
class SmtpCorreoTest {

    @Container
    static final GenericContainer<?> MAILPIT = new GenericContainer<>("axllent/mailpit:v1.21")
            .withExposedPorts(1025, 8025)
            .waitingFor(Wait.forHttp("/api/v1/info").forPort(8025));

    private GraphMailClient cliente(String buzonPrueba) {
        PaycontrolProperties.Graph.Mail.Smtp smtp = new PaycontrolProperties.Graph.Mail.Smtp(
                MAILPIT.getHost(), MAILPIT.getMappedPort(1025), null, null, "notificaciones@paycontrol.pro",
                "PayControl · DP World Logistics", false);
        PaycontrolProperties.Graph.Mail mail = new PaycontrolProperties.Graph.Mail(
                PaycontrolProperties.Graph.Mail.Proveedor.SMTP, null, List.of("copia.fija@dpworld.com"), true, true,
                buzonPrueba, smtp);
        PaycontrolProperties props = mock(PaycontrolProperties.class);
        PaycontrolProperties.Graph graph = mock(PaycontrolProperties.Graph.class);
        when(props.graph()).thenReturn(graph);
        when(graph.mail()).thenReturn(mail);
        return new GraphMailClient(mock(GraphHttp.class), props);
    }

    @Test
    @DisplayName("Sale desde notificaciones@paycontrol.pro con Para, CC, copia fija, logo incrustado y adjunto")
    void enviaPorSmtp() throws Exception {
        byte[] png = {(byte) 0x89, 'P', 'N', 'G', 13, 10, 26, 10};
        cliente("fraypomarx@gmail.com").enviar(
                List.of("ana@pe.dpworld.com", "no es correo"), List.of("dpwl.gestiondevb@dpworld.com"),
                "Solicitud de anticipo registrada · VB1-10-26", "<p>Hola <img src=\"cid:logo-dpworld\"></p>",
                List.of(new GraphMailClient.Adjunto("dpworld-logo.png", "image/png", png, "logo-dpworld"),
                        new GraphMailClient.Adjunto("factura F001-1.pdf", "application/pdf", "%PDF-1.4".getBytes())));

        JsonNode lista = get("/api/v1/search?query=" + java.net.URLEncoder.encode("subject:\"VB1-10-26\"", "UTF-8"));
        assertThat(lista.path("messages").size()).isEqualTo(1);
        JsonNode m = get("/api/v1/message/" + lista.path("messages").get(0).path("ID").asText());
        assertThat(m.path("From").path("Address").asText()).isEqualTo("notificaciones@paycontrol.pro");
        assertThat(m.path("From").path("Name").asText()).isEqualTo("PayControl · DP World Logistics");
        assertThat(m.path("To")).extracting(t -> t.path("Address").asText()).containsExactly("ana@pe.dpworld.com");
        assertThat(m.path("Cc")).extracting(t -> t.path("Address").asText())
                .containsExactly("dpwl.gestiondevb@dpworld.com", "copia.fija@dpworld.com");
        assertThat(m.path("Subject").asText()).isEqualTo("Solicitud de anticipo registrada · VB1-10-26");
        assertThat(m.path("Inline")).extracting(a -> a.path("ContentID").asText()).containsExactly("logo-dpworld");
        assertThat(m.path("Attachments")).extracting(a -> a.path("FileName").asText())
                .containsExactly("factura F001-1.pdf");
    }

    @Test
    @DisplayName("Cada correo lleva tambien su version en texto plano, con los enlaces legibles")
    void textoPlano() throws Exception {
        cliente("fraypomarx@gmail.com").enviar(List.of("texto@pe.dpworld.com"), List.of(), "Texto plano",
                "<html><head><style>p{}</style></head><body><div style=\"display:none\">oculto</div>"
                        + "<h1>Registrado</h1><p>C&oacute;digo&nbsp;VB1</p><a href=\"https://paycontrol.pro\">Ir a "
                        + "PayControl</a></body></html>", List.of());
        JsonNode lista = get("/api/v1/search?query=" + java.net.URLEncoder.encode("subject:\"Texto plano\"", "UTF-8"));
        JsonNode m = get("/api/v1/message/" + lista.path("messages").get(0).path("ID").asText());
        String texto = m.path("Text").asText();
        assertThat(texto).contains("Registrado").contains("Código VB1").contains("Ir a PayControl (https://paycontrol.pro)")
                .doesNotContain("oculto").doesNotContain("<");
        assertThat(m.path("HTML").asText()).contains("<h1>Registrado</h1>");
    }

    @Test
    @DisplayName("Con SMTP, las pruebas van al buzon de prueba: el remitente no tiene buzon")
    void buzonDePrueba() {
        assertThat(cliente("FrayPomaRx@gmail.com").buzonQueEnvia()).isEqualTo("fraypomarx@gmail.com");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> cliente(null).buzonQueEnvia())
                .hasMessageContaining("MAIL_BUZON_PRUEBA");
    }

    private static JsonNode get(String ruta) throws Exception {
        String url = "http://" + MAILPIT.getHost() + ":" + MAILPIT.getMappedPort(8025) + ruta;
        HttpResponse<String> r = HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create(url)).build(),
                HttpResponse.BodyHandlers.ofString());
        return new ObjectMapper().readTree(r.body());
    }
}
