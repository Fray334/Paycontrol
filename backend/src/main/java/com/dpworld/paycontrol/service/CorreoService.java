package com.dpworld.paycontrol.service;

import com.dpworld.paycontrol.config.PaycontrolProperties;
import com.dpworld.paycontrol.domain.Anticipo;
import com.dpworld.paycontrol.graph.GraphMailClient;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Correos transaccionales de la aplicacion.
 *
 * <p>Reproduce el mensaje de confirmacion que enviaba el flujo 'Solicitud de anticipo 1.0'.
 * Todo valor procedente del usuario se escapa antes de incrustarse en el HTML: sin ese
 * paso, un nombre de beneficiario con etiquetas convertiria el correo en un vector de
 * inyeccion contra quien lo abre.
 */
@Service
public class CorreoService {

    private static final Logger log = LoggerFactory.getLogger(CorreoService.class);
    private static final DateTimeFormatter FORMATO = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm");

    private final GraphMailClient mail;
    private final PaycontrolProperties props;
    private final ZoneId zona;

    public CorreoService(GraphMailClient mail, PaycontrolProperties props) {
        this.mail = mail;
        this.props = props;
        this.zona = ZoneId.of(props.rules().zonaHoraria());
    }

    /**
     * Confirmacion al solicitante. Los destinatarios salen del propio registro, nunca de la
     * peticion HTTP.
     */
    public void confirmacionSolicitud(Anticipo anticipo, List<String> copia) {
        List<String> para = new ArrayList<>();
        if (anticipo.getEmailUsuario() != null) {
            para.add(anticipo.getEmailUsuario());
        }

        String asunto = "Solicitud de Anticipo Registrada para " + textoPlano(anticipo.getRazonSocial());
        String cuerpo = plantillaConfirmacion(anticipo);

        try {
            mail.enviar(para, copia, asunto, cuerpo);
        } catch (Exception e) {
            // El correo es una notificacion, no parte de la transaccion de negocio: si falla,
            // la solicitud sigue registrada y el fallo queda en el log.
            log.error("No se pudo enviar la confirmacion del anticipo {}: {}",
                    anticipo.getSpId(), e.getMessage());
        }
    }

    private String plantillaConfirmacion(Anticipo a) {
        StringBuilder filas = new StringBuilder();
        fila(filas, "Fecha de Registro", a.getFecha() == null ? "" : FORMATO.format(a.getFecha().atZone(zona)));
        fila(filas, "Código de Anticipo", a.getCodigoAnticipo());
        fila(filas, "Solicitante", a.getSolicitante());
        fila(filas, "Concepto", a.getConcepto());
        fila(filas, "Razón Social del Beneficiario", a.getRazonSocial());
        fila(filas, "RUC del Beneficiario", a.getRucBeneficiario());
        fila(filas, "Moneda", a.getMoneda());
        fila(filas, "Importe", a.getImporte() == null ? "" : a.getImporte().toPlainString());
        fila(filas, "Número de cuenta o código de pago", a.getCuentaCorriente());
        fila(filas, "Tipo de operación", a.getTipoOperacion());
        fila(filas, "¿Asume Logistics?", a.getAsumeLogistics());
        fila(filas, "BL", a.getReferenciaBl());
        fila(filas, "BK / Línea de Budget", a.getReferenciaBk());
        fila(filas, "Cliente", a.getCliente());
        fila(filas, "Área", a.getArea());
        fila(filas, "Usuario Solicitante", a.getEmailUsuario());

        return """
                <div style="background-color:#f4f4f4;padding:20px;font-family:Arial,sans-serif;">
                  <div style="max-width:600px;margin:0 auto;background:#ffffff;border-radius:8px;
                              overflow:hidden;box-shadow:0 4px 15px rgba(0,0,0,0.1);">
                    <div style="background-color:#2969b0;color:#ffffff;padding:25px;text-align:center;">
                      <h1 style="margin:0;font-size:24px;">Confirmación de Solicitud de Anticipo</h1>
                    </div>
                    <div style="padding:20px 30px;">
                      <p style="font-size:16px;color:#333333;line-height:1.5;">
                        Hola,<br><br>
                        Se ha registrado exitosamente su solicitud con los siguientes detalles:
                      </p>
                      <table style="width:100%%;border-collapse:collapse;margin-top:20px;font-size:14px;">
                        <tbody>%s</tbody>
                      </table>
                      <p style="margin-top:24px;padding:12px 14px;background:#fff6e5;border-left:4px solid #f0ad4e;
                                font-size:14px;color:#664d03;">
                        Recuerde que las solicitudes registradas después del mediodía (%s) se procesan
                        al día siguiente.
                      </p>
                      <p style="margin-top:20px;font-size:14px;color:#555555;">
                        Una vez efectuado el pago, deberá adjuntar la(s) factura(s) desde el módulo de
                        historial. Mientras existan anticipos sin rendir no podrá registrar nuevas solicitudes.
                      </p>
                    </div>
                    <div style="padding:16px 30px;background:#fafafa;font-size:12px;color:#888888;text-align:center;">
                      PayControl · DP World Logistics · Mensaje automático, no responda a este correo.
                    </div>
                  </div>
                </div>
                """.formatted(filas.toString(), escapar(props.rules().horaCorte()));
    }

    private static void fila(StringBuilder sb, String etiqueta, String valor) {
        sb.append("""
                <tr style="background-color:#f8f9fa;">
                  <td style="padding:12px 15px;border-bottom:1px solid #dee2e6;color:#111111;font-weight:bold;">%s:</td>
                  <td style="padding:12px 15px;border-bottom:1px solid #dee2e6;color:#333333;">%s</td>
                </tr>
                """.formatted(escapar(etiqueta), escapar(valor)));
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
