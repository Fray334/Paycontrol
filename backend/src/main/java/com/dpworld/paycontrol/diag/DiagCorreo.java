package com.dpworld.paycontrol.diag;

import com.dpworld.paycontrol.config.PaycontrolProperties;
import com.dpworld.paycontrol.domain.Anticipo;
import com.dpworld.paycontrol.graph.GraphMailClient;
import com.dpworld.paycontrol.service.CorreoService;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * SONDA TEMPORAL (borrar tras usarla). Comprueba el reparto de copias por area y sede, deja el
 * HTML del aviso en /tmp/correo para poder mirarlo, y manda una prueba a un solo buzon.
 */
@Component
@ConditionalOnProperty(name = "diag.correo", havingValue = "true")
public class DiagCorreo implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(DiagCorreo.class);

    private final PaycontrolProperties props;
    private final CorreoService correos;
    private final GraphMailClient mail;

    public DiagCorreo(PaycontrolProperties props, CorreoService correos, GraphMailClient mail) {
        this.props = props;
        this.correos = correos;
        this.mail = mail;
    }

    @Override
    public void run(ApplicationArguments args) throws Exception {
        // 1. Reparto por area y sede.
        String[][] casos = {
                {"Servicios Logísticos Integrales", "Callao"},
                {"SERVICIOS LOGISTICOS INTEGRALES", "Paita"},
                {"FFWW", "Callao"},
                {"FFWD", "Paita"},
                {"Costos", "Callao"},
                {"Costos", "Paita"},
                {"Atención al Cliente", "Callao"},
                {"Área que no existe", "Paita"},
                {null, null},
        };
        for (String[] caso : casos) {
            log.info("CORREO area={} sede={} -> copia={}", caso[0], caso[1],
                    props.correo().copiaDe(caso[0], caso[1]));
        }

        // 2. HTML del aviso, con un anticipo de ejemplo.
        Anticipo a = ejemplo();
        String html = (String) invocarPlantilla(a);
        Path carpeta = Path.of("/tmp/correo");
        if (Files.isDirectory(carpeta)) {
            Files.writeString(carpeta.resolve("aviso-registro.html"), html);
            log.info("CORREO html escrito en {} ({} caracteres)", carpeta.resolve("aviso-registro.html"), html.length());
        } else {
            log.info("CORREO html generado ({} caracteres); no hay carpeta /tmp/correo para dejarlo", html.length());
        }

        // 3. Envio de prueba a un unico buzon, nunca a las casillas de area.
        String destino = System.getenv("DIAG_CORREO_DESTINO");
        if (destino != null && !destino.isBlank()) {
            mail.enviar(List.of(destino), List.of(), "[PRUEBA] Solicitud de anticipo registrada · "
                    + a.getCodigoAnticipo() + " · " + a.getRazonSocial(), html);
            log.info("CORREO prueba enviada a {}", destino);
        }
        log.info("CORREO FIN");
    }

    /** La plantilla es privada a proposito; para la sonda basta con la reflexion. */
    private Object invocarPlantilla(Anticipo a) throws Exception {
        var metodo = CorreoService.class.getDeclaredMethod("plantillaConfirmacion", Anticipo.class);
        metodo.setAccessible(true);
        return metodo.invoke(correos, a);
    }

    private static Anticipo ejemplo() {
        Anticipo a = new Anticipo();
        a.setSpId(4321L);
        a.setCodigoAnticipo("VB4321-09-26");
        a.setFecha(Instant.now());
        a.setSolicitante("Fray Poma");
        a.setEmailUsuario("fray.poma@dpworld.com");
        a.setArea("Visto Bueno");
        a.setAreaGeneral("Servicios Logísticos Integrales");
        a.setSede("Callao");
        a.setConcepto("Visto Bueno");
        a.setTipoOperacion("Marítimo");
        a.setCliente("20100047218 - COMPAÑIA IMPORTADORA DEL PACIFICO S.A.");
        a.setReferenciaBl("MEDUXX123456");
        a.setReferenciaBk("BK7788990");
        a.setAsumeLogistics("No");
        a.setRazonSocial("IAN TAYLOR PERU S.A.C.");
        a.setRucBeneficiario("20345286081");
        a.setCuentaCorriente("194-2513177-0-11");
        a.setMoneda("USD");
        a.setImporte(new BigDecimal("12450.75"));
        return a;
    }
}
