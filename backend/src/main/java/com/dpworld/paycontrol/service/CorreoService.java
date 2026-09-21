package com.dpworld.paycontrol.service;

import com.dpworld.paycontrol.config.PaycontrolProperties;
import com.dpworld.paycontrol.domain.Anticipo;
import com.dpworld.paycontrol.graph.GraphMailClient;
import java.math.BigDecimal;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Correos transaccionales de la aplicacion.
 *
 * <p>Sustituye al aviso del flujo 'Solicitud de anticipo 1.0'. Tres diferencias con aquel:
 * <ul>
 *   <li>El ejecutivo se resuelve por su correo, no buscandolo por nombre en el directorio y
 *       quedandose con el primer resultado: con dos personas de nombre parecido, aquello avisaba
 *       a quien no era y nadie se enteraba.</li>
 *   <li>Las casillas de cada area estan en configuracion, no escritas entre el codigo.</li>
 *   <li>Todo valor que escribe el usuario se escapa antes de entrar en el HTML; sin ese paso, un
 *       nombre de beneficiario con etiquetas convierte el aviso en un ataque contra quien lo abre.</li>
 * </ul>
 *
 * <p>El HTML esta hecho con tablas y estilos en linea a proposito: Outlook —donde se va a leer—
 * ignora hojas de estilo, flexbox y grid, y cualquier maquetacion moderna se ve rota.
 */
@Service
public class CorreoService {

    private static final Logger log = LoggerFactory.getLogger(CorreoService.class);
    private static final DateTimeFormatter FORMATO = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm");

    private static final String AZUL = "#0b3d75";
    private static final String AZUL_CLARO = "#eaf1f8";
    private static final String BORDE = "#dfe4ea";
    private static final String TEXTO = "#1f2933";
    private static final String SUAVE = "#5c6b7a";

    /** Identificador con el que el cuerpo referencia al logo incrustado. */
    private static final String CID_LOGO = "logo-dpworld";
    private static final String RUTA_LOGO = "correo/dpworld-logo.png";

    private final GraphMailClient mail;
    private final PaycontrolProperties props;
    private final ZoneId zona;
    /** El logo se lee una vez: es el mismo en todos los correos. */
    private final byte[] logo;

    public CorreoService(GraphMailClient mail, PaycontrolProperties props) {
        this.mail = mail;
        this.props = props;
        this.zona = ZoneId.of(props.rules().zonaHoraria());
        this.logo = leerLogo();
    }

    /**
     * El logo va dentro del correo, no enlazado a una web.
     *
     * <p>Outlook no descarga imagenes externas hasta que el lector lo autoriza, asi que un
     * {@code <img src="https://...">} se ve como un hueco en la mayoria de los buzones; ademas, el
     * dia que esa direccion deje de existir se romperia el pie de todos los correos ya enviados.
     */
    private static byte[] leerLogo() {
        try (java.io.InputStream in = CorreoService.class.getClassLoader().getResourceAsStream(RUTA_LOGO)) {
            return in == null ? null : in.readAllBytes();
        } catch (java.io.IOException e) {
            LoggerFactory.getLogger(CorreoService.class).warn("No se pudo leer el logo del correo: {}", e.getMessage());
            return null;
        }
    }

    /**
     * Aviso de anticipo registrado.
     *
     * <p>Va al solicitante, al ejecutivo y —si esta configurado— a la agencia o beneficiario, con
     * copia a las casillas del area. Los destinatarios salen del registro y de la configuracion,
     * nunca de la peticion HTTP: si el «para» lo pusiera quien envia el formulario, cualquiera
     * podria usar la aplicacion para mandar correos a donde quisiera con el membrete de la casa.
     *
     * @param copia correos del ejecutivo y de la cadena de aprobacion
     */
    public void confirmacionSolicitud(Anticipo anticipo, List<String> copia) {
        LinkedHashSet<String> para = new LinkedHashSet<>();
        anadir(para, anticipo.getEmailUsuario());
        if (copia != null) {
            copia.forEach(c -> anadir(para, c));
        }
        if (props.correo().incluirAgencia()) {
            anadir(para, anticipo.getEmailAgencia());
        }

        List<String> casillas = props.correo().copiaDe(
                anticipo.getAreaGeneral() == null ? anticipo.getArea() : anticipo.getAreaGeneral(),
                anticipo.getSede());

        String asunto = "Solicitud de anticipo registrada · "
                + textoPlano(anticipo.getCodigoAnticipo() == null ? "" : anticipo.getCodigoAnticipo())
                + " · " + textoPlano(anticipo.getRazonSocial());

        try {
            List<GraphMailClient.Adjunto> incrustados = logo == null ? List.of()
                    : List.of(new GraphMailClient.Adjunto("dpworld-logo.png", "image/png", logo, CID_LOGO));
            mail.enviar(new ArrayList<>(para), casillas, asunto, plantillaConfirmacion(anticipo), incrustados);
            log.info("Aviso de registro del anticipo {} enviado a {} destinatario(s), {} en copia",
                    anticipo.getSpId(), para.size(), casillas.size());
        } catch (Exception e) {
            // El correo es una notificacion, no parte de la transaccion de negocio: si falla,
            // la solicitud sigue registrada y el fallo queda en el log.
            log.error("No se pudo enviar la confirmacion del anticipo {}: {}",
                    anticipo.getSpId(), e.getMessage());
        }
    }

    /**
     * Envia el aviso a un unico buzon, por el mismo camino que el real.
     *
     * <p>Existe porque la primera prueba se hizo por un atajo —cuerpo si, adjuntos no— y el logo
     * llegaba roto sin que fallara nada: la plantilla estaba bien y la prueba mal. Cualquier
     * comprobacion tiene que recorrer el mismo codigo que el envio de verdad.
     */
    public void enviarPrueba(String destino, Anticipo ejemplo) {
        List<GraphMailClient.Adjunto> incrustados = logo == null ? List.of()
                : List.of(new GraphMailClient.Adjunto("dpworld-logo.png", "image/png", logo, CID_LOGO));
        mail.enviar(List.of(destino), List.of(),
                "[PRUEBA] Solicitud de anticipo registrada · "
                        + textoPlano(ejemplo.getCodigoAnticipo()) + " · " + textoPlano(ejemplo.getRazonSocial()),
                plantillaConfirmacion(ejemplo), incrustados);
        log.info("Aviso de prueba enviado a {} ({} bytes de logo incrustado)", destino,
                logo == null ? 0 : logo.length);
    }

    // ---------------------------------------------------------------------------------
    // Plantilla
    // ---------------------------------------------------------------------------------

    private String plantillaConfirmacion(Anticipo a) {
        String codigo = a.getCodigoAnticipo() == null || a.getCodigoAnticipo().isBlank()
                ? "Pendiente de asignar" : a.getCodigoAnticipo();
        String importe = a.getImporte() == null ? "—"
                : (a.getMoneda() == null ? "" : a.getMoneda() + " ") + moneda(a.getImporte());

        StringBuilder operacion = new StringBuilder();
        fila(operacion, "Fecha de registro", a.getFecha() == null ? "" : FORMATO.format(a.getFecha().atZone(zona)));
        fila(operacion, "Solicitante", a.getSolicitante());
        fila(operacion, "Usuario que registra", a.getEmailUsuario());
        fila(operacion, "Área", a.getArea() == null ? a.getAreaGeneral() : a.getArea());
        fila(operacion, "Sede", a.getSede());
        fila(operacion, "Concepto", a.getConcepto());
        fila(operacion, "Tipo de operación", a.getTipoOperacion());
        fila(operacion, "Cliente", a.getCliente());
        fila(operacion, "BL / Referencia", a.getReferenciaBl());
        fila(operacion, "BK / Línea de budget", a.getReferenciaBk());
        fila(operacion, "¿Asume Logistics?", a.getAsumeLogistics());

        StringBuilder pago = new StringBuilder();
        fila(pago, "Beneficiario", a.getRazonSocial());
        fila(pago, "RUC del beneficiario", a.getRucBeneficiario());
        fila(pago, "Número de cuenta o código de pago", a.getCuentaCorriente());
        fila(pago, "Moneda", a.getMoneda());

        return """
                <!DOCTYPE html>
                <html lang="es"><head><meta charset="utf-8">
                <meta name="viewport" content="width=device-width,initial-scale=1"></head>
                <body style="margin:0;padding:0;background:#f2f4f7;">
                  <div style="display:none;max-height:0;overflow:hidden;opacity:0;">
                    %s · %s · registrado correctamente
                  </div>
                  <table role="presentation" width="100%%" cellpadding="0" cellspacing="0"
                         style="background:#f2f4f7;padding:24px 12px;">
                    <tr><td align="center">
                      <table role="presentation" width="640" cellpadding="0" cellspacing="0"
                             style="width:640px;max-width:100%%;background:#ffffff;border:1px solid %s;
                                    border-radius:6px;overflow:hidden;
                                    font-family:'Segoe UI',Arial,Helvetica,sans-serif;">

                        <tr><td style="background:%s;padding:26px 28px 22px;">
                          <div style="color:#ffffff;font-size:30px;font-weight:300;letter-spacing:1.4px;
                                      line-height:1.1;">
                            PayControl
                          </div>
                          <div style="color:#b9d1ea;font-size:12px;margin-top:6px;letter-spacing:.4px;">
                            DP World Logistics · Solicitudes de anticipo
                          </div>
                        </td></tr>

                        <tr><td style="padding:26px 28px 6px;">
                          <div style="font-size:12px;color:%s;text-transform:uppercase;letter-spacing:.6px;">
                            Constancia de registro
                          </div>
                          <h1 style="margin:6px 0 0;font-size:21px;line-height:1.3;color:%s;font-weight:600;">
                            Su solicitud de anticipo quedó registrada
                          </h1>
                        </td></tr>

                        <tr><td style="padding:18px 28px 0;">
                          <table role="presentation" width="100%%" cellpadding="0" cellspacing="0"
                                 style="background:%s;border:1px solid %s;border-radius:6px;">
                            <tr>
                              <td style="padding:16px 18px;">
                                <div style="font-size:11px;color:%s;text-transform:uppercase;letter-spacing:.6px;">
                                  Código de anticipo
                                </div>
                                <div style="font-size:22px;font-weight:700;color:%s;margin-top:4px;
                                            font-family:Consolas,'Courier New',monospace;">%s</div>
                              </td>
                              <td style="padding:16px 18px;text-align:right;">
                                <div style="font-size:11px;color:%s;text-transform:uppercase;letter-spacing:.6px;">
                                  Importe solicitado
                                </div>
                                <div style="font-size:22px;font-weight:700;color:%s;margin-top:4px;">%s</div>
                              </td>
                            </tr>
                          </table>
                        </td></tr>

                        %s
                        %s

                        <tr><td style="padding:10px 28px 0;font-size:12px;color:%s;line-height:1.6;">
                          * Las solicitudes registradas después del mediodía (%s) se procesan al día siguiente.
                        </td></tr>

                        <tr><td style="padding:16px 28px 24px;font-size:13px;color:%s;line-height:1.6;">
                          Una vez efectuado el pago, adjunte la factura desde el módulo
                          <strong>Historial y rendición</strong> de PayControl. Mientras existan anticipos
                          sin rendir no podrá registrar nuevas solicitudes.
                        </td></tr>

                        <tr><td style="background:#f7f9fb;border-top:1px solid %s;padding:26px 28px 24px;
                                       text-align:center;">
                          <img src="cid:%s" alt="DP World" width="92" height="92"
                               style="display:inline-block;width:92px;height:92px;border:0;outline:none;">
                          <div style="margin-top:12px;font-size:13px;color:%s;font-weight:600;
                                      letter-spacing:.3px;">
                            PayControl · DP World Logistics
                          </div>
                          <div style="margin-top:8px;font-size:11px;color:%s;line-height:1.7;">
                            Mensaje automático. No responda a este correo; para cualquier consulta
                            escriba al área correspondiente.<br>
                            © %s DP World Logistics. Uso interno.
                          </div>
                        </td></tr>
                      </table>
                    </td></tr>
                  </table>
                </body></html>
                """.formatted(
                escapar(codigo), escapar(a.getRazonSocial()),
                BORDE, AZUL, SUAVE, TEXTO,
                AZUL_CLARO, BORDE, SUAVE, AZUL, escapar(codigo), SUAVE, AZUL, escapar(importe),
                seccion("Datos de la operación", operacion.toString()),
                seccion("Datos de pago", pago.toString()),
                SUAVE, escapar(props.rules().horaCorte()),
                TEXTO, BORDE, CID_LOGO, TEXTO, SUAVE,
                java.time.Year.now(zona).getValue());
    }

    private static String seccion(String titulo, String filas) {
        return """
                <tr><td style="padding:22px 28px 0;">
                  <div style="font-size:12px;color:%s;text-transform:uppercase;letter-spacing:.6px;
                              border-bottom:1px solid %s;padding-bottom:6px;margin-bottom:2px;">%s</div>
                  <table role="presentation" width="100%%" cellpadding="0" cellspacing="0"
                         style="font-size:13px;color:%s;">%s</table>
                </td></tr>
                """.formatted(SUAVE, BORDE, escapar(titulo), TEXTO, filas);
    }

    private static void fila(StringBuilder sb, String etiqueta, String valor) {
        if (valor == null || valor.isBlank()) {
            return;
        }
        sb.append("""
                <tr>
                  <td style="padding:9px 0;border-bottom:1px solid %s;color:%s;width:44%%;
                             vertical-align:top;">%s</td>
                  <td style="padding:9px 0;border-bottom:1px solid %s;color:%s;font-weight:600;
                             vertical-align:top;">%s</td>
                </tr>
                """.formatted(BORDE, SUAVE, escapar(etiqueta), BORDE, TEXTO, escapar(valor)));
    }

    private static String moneda(BigDecimal valor) {
        DecimalFormatSymbols simbolos = new DecimalFormatSymbols(Locale.ROOT);
        simbolos.setGroupingSeparator(',');
        simbolos.setDecimalSeparator('.');
        return new DecimalFormat("#,##0.00", simbolos).format(valor);
    }

    private static void anadir(LinkedHashSet<String> destinos, String correo) {
        if (correo != null && correo.contains("@")) {
            destinos.add(correo.trim());
        }
    }

    /** Escape de HTML. Imprescindible: estos valores los escribe el usuario. */
    static String escapar(String valor) {
        if (valor == null) {
            return "";
        }
        return valor.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("'", "&#39;");
    }

    /** Para asuntos de correo, que no admiten marcado. */
    static String textoPlano(String valor) {
        return valor == null ? "" : valor.replaceAll("[\\r\\n<>]", " ").trim();
    }
}
