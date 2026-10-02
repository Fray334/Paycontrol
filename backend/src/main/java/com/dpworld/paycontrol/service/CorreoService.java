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
    private final DestinatariosService destinatarios;
    private final ZoneId zona;
    /** El logo se lee una vez: es el mismo en todos los correos. */
    private final byte[] logo;

    public CorreoService(GraphMailClient mail, PaycontrolProperties props, DestinatariosService destinatarios) {
        this.mail = mail;
        this.props = props;
        this.destinatarios = destinatarios;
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
     * <p>Los fijos (quien registra, el ejecutivo y la agencia) van siempre en «Para»; los demas los
     * configuran los administradores por area y sede (docs/specs/destinatarios-registro.md). En
     * modo PRUEBA no sale a nadie mas que al buzon que envia.
     *
     * @param copia correos del ejecutivo y de la cadena de aprobacion
     */
    public void confirmacionSolicitud(Anticipo anticipo, List<String> copia) {
        try {
            Reparto r = repartoDeRegistro(anticipo, copia);
            if (destinatarios.modo() == DestinatariosService.Modo.PRUEBA) {
                String buzon = enviarRegistroDePrueba(anticipo, r);
                log.info("Aviso de registro del anticipo {} en modo PRUEBA: solo a {}", anticipo.getSpId(), buzon);
                return;
            }
            mail.enviar(r.para(), r.cc(), asuntoRegistro(anticipo), plantillaConfirmacion(anticipo, ""), incrustados());
            log.info("Aviso de registro del anticipo {} enviado a {} destinatario(s), {} en copia",
                    anticipo.getSpId(), r.para().size(), r.cc().size());
        } catch (Exception e) {
            // El correo es una notificacion, no parte de la transaccion de negocio: si falla,
            // la solicitud sigue registrada y el fallo queda en el log.
            log.error("No se pudo enviar la confirmacion del anticipo {}: {}",
                    anticipo.getSpId(), e.getMessage());
        }
    }

    /** Quien recibe el aviso de registro de un anticipo. */
    public record Reparto(List<String> para, List<String> cc) {
    }

    public Reparto repartoDeRegistro(Anticipo anticipo, List<String> copia) {
        LinkedHashSet<String> para = new LinkedHashSet<>();
        anadir(para, anticipo.getEmailUsuario());
        if (copia != null) {
            copia.forEach(c -> anadir(para, c));
        }
        if (props.correo().incluirAgencia()) {
            anadir(para, anticipo.getEmailAgencia());
        }
        DestinatariosService.Resueltos configurados = destinatarios.resolver(anticipo);
        configurados.para().forEach(c -> anadir(para, c));
        LinkedHashSet<String> cc = new LinkedHashSet<>();
        configurados.cc().forEach(c -> anadir(cc, c));
        cc.removeAll(para);
        return new Reparto(new ArrayList<>(para), new ArrayList<>(cc));
    }

    /**
     * Manda el aviso solo al buzon que envia, con una franja que dice a quien le habria llegado. Lo
     * usan el modo PRUEBA y el boton «Enviar ejemplo». Recorre el mismo codigo que el envio real: la
     * primera prueba del aviso se hizo por un atajo y el logo llegaba roto sin que fallara nada.
     *
     * @return el buzon al que se envio
     */
    public String enviarRegistroDePrueba(Anticipo anticipo, Reparto r) {
        String buzon = mail.buzonQueEnvia();
        String banda = banda("<strong>PRUEBA</strong> · Este correo no se envió a nadie más. Le llegaría a:<br>"
                + "<strong>Para:</strong> " + escapar(String.join(", ", r.para()))
                + (r.cc().isEmpty() ? "" : "<br><strong>CC:</strong> " + escapar(String.join(", ", r.cc()))));
        mail.enviar(List.of(buzon), List.of(), "[PRUEBA] " + asuntoRegistro(anticipo),
                plantillaConfirmacion(anticipo, banda), incrustados(), false);
        return buzon;
    }

    private String asuntoRegistro(Anticipo anticipo) {
        return "Solicitud de anticipo registrada · "
                + textoPlano(anticipo.getCodigoAnticipo() == null ? "" : anticipo.getCodigoAnticipo())
                + " · " + textoPlano(anticipo.getRazonSocial());
    }

    private List<GraphMailClient.Adjunto> incrustados() {
        return logo == null ? List.of()
                : List.of(new GraphMailClient.Adjunto("dpworld-logo.png", "image/png", logo, CID_LOGO));
    }

    // ---------------------------------------------------------------------------------
    // Acceso (F6): enlace para definir la contrasena
    // ---------------------------------------------------------------------------------

    /**
     * Enlace para crear la contrasena (cuenta nueva) o cambiarla (cuenta existente).
     *
     * <p>El enlace lleva a la propia aplicacion, no a la pagina de Firebase: la persona ve la misma
     * marca que en el acceso, y desde ahi sigue al segundo factor sin cambiar de sitio. A las
     * agencias les llega desde el buzon corporativo, que es lo que les dice que no es un engano.
     */
    public void enlaceAcceso(String destino, String codigo, boolean cuentaNueva) {
        String url = props.correo().urlAplicacion().replaceAll("/+$", "") + "/definir-contrasena?oobCode="
                + java.net.URLEncoder.encode(codigo, java.nio.charset.StandardCharsets.UTF_8);
        String titulo = cuentaNueva ? "Cree su contraseña de PayControl" : "Cambie su contraseña de PayControl";
        StringBuilder cuerpo = new StringBuilder();
        cuerpo.append(parrafo(cuentaNueva
                ? "Su correo <strong>" + escapar(destino) + "</strong> está autorizado para registrar solicitudes "
                  + "de anticipo en PayControl. Para entrar por primera vez, cree su contraseña con el botón de abajo."
                : "Se pidió cambiar la contraseña de <strong>" + escapar(destino) + "</strong> en PayControl. "
                  + "Si no lo pidió usted, ignore este correo: su contraseña actual sigue valiendo."));
        cuerpo.append(parrafo("Después le pediremos configurar la verificación en dos pasos con una aplicación de "
                + "autenticación en su teléfono (Google Authenticator, Microsoft Authenticator o similar)."
                + (cuentaNueva ? "" : " Si ya la tiene configurada, se mantiene.")));
        cuerpo.append(parrafo("<span style=\"color:" + SUAVE + ";font-size:12px;\">El enlace sirve una sola vez y "
                + "caduca en una hora. Si caduca, pida otro en la pantalla de acceso con «¿Primera vez u olvidó su "
                + "contraseña?».</span>"));
        List<GraphMailClient.Adjunto> incrustados = logo == null ? List.of()
                : List.of(new GraphMailClient.Adjunto("dpworld-logo.png", "image/png", logo, CID_LOGO));
        mail.enviar(List.of(destino), List.of(), titulo,
                marcoConBanda(titulo, "Acceso", titulo, "", cuerpo.toString(),
                        cuentaNueva ? "Crear mi contraseña" : "Cambiar mi contraseña", url),
                incrustados);
    }

    // ---------------------------------------------------------------------------------
    // Avisos de pendientes (fase 3)
    // ---------------------------------------------------------------------------------

    /**
     * Resumen semanal de una persona: lo que tiene por rendir y lo que tiene el pago por confirmar.
     *
     * @param destinatarioReal en la prueba, a quien le llegaria de verdad; nulo en un envio real
     */
    public void resumenPendientes(String destino, AvisoPendientesService.Destinatario d, int gracia,
                                  String destinatarioReal) {
        long porRendir = d.porRendir();
        long vencidos = d.vencidos(gracia);
        long porConfirmar = d.porConfirmar();

        StringBuilder cuerpo = new StringBuilder();
        cuerpo.append(parrafo("Estos son los anticipos que figuran a su nombre en PayControl y que todavía "
                + "no se han cerrado."));
        cuerpo.append(cifras(new String[][] {
                {"Por rendir", String.valueOf(porRendir)},
                {"Vencidos", String.valueOf(vencidos)},
                {"Pago por confirmar", String.valueOf(porConfirmar)}}));

        List<AvisoPendientesService.Item> rendir = d.items().stream().filter(i -> !i.porConfirmar()).toList();
        List<AvisoPendientesService.Item> confirmar = d.items().stream().filter(AvisoPendientesService.Item::porConfirmar).toList();
        if (!rendir.isEmpty()) {
            cuerpo.append(subtitulo("Pendientes de factura"));
            cuerpo.append(parrafo("Pagados y sin factura, o rendidos y devueltos para corregir. Pasados " + gracia
                    + " días desde el registro, un anticipo sin rendir impide registrar solicitudes nuevas."));
            cuerpo.append(tablaAnticipos(rendir, gracia));
        }
        if (!confirmar.isEmpty()) {
            cuerpo.append(subtitulo("¿Ya se pagaron?"));
            cuerpo.append(parrafo("Están aprobados y enviados a contabilidad, pero no consta la transferencia. "
                    + "Confírmelo en PayControl cuando lo reciba. Mientras tanto puede adjuntar y rendir la "
                    + "factura igual; solo se dan por pagados cuando alguien lo confirma o se adjunta la "
                    + "constancia de pago."));
            cuerpo.append(tablaAnticipos(confirmar, gracia));
        }

        String asunto = "Tiene " + porRendir + (porRendir == 1 ? " anticipo" : " anticipos") + " por rendir"
                + (porConfirmar > 0 ? " y " + porConfirmar + " por confirmar" : "");
        enviarAviso(destino, asunto, destinatarioReal,
                marco(asunto, "Resumen semanal", "Sus anticipos pendientes", destinatarioReal, cuerpo.toString(),
                        "Ir a Historial y rendición"));
    }

    /** Recordatorio: a 3 dias del fin de la gracia o el dia que vence. */
    public void recordatorioVencimiento(String destino, AvisoPendientesService.Destinatario d, boolean venceHoy,
                                        int gracia, String destinatarioReal) {
        int n = d.items().size();
        String titulo = venceHoy
                ? (n == 1 ? "Hoy vence el plazo para rendir un anticipo" : "Hoy vence el plazo para rendir " + n + " anticipos")
                : (n == 1 ? "Quedan 3 días para rendir un anticipo" : "Quedan 3 días para rendir " + n + " anticipos");
        StringBuilder cuerpo = new StringBuilder();
        cuerpo.append(parrafo(venceHoy
                ? "Hoy se cumplen los " + gracia + " días de gracia. Si no se adjunta la factura, a partir de "
                  + "mañana no podrá registrar solicitudes nuevas."
                : "En 3 días se cumplen los " + gracia + " días de gracia. Adjunte la factura antes para no "
                  + "quedar bloqueado."));
        cuerpo.append(tablaAnticipos(d.items(), gracia));
        enviarAviso(destino, titulo, destinatarioReal,
                marco(titulo, venceHoy ? "Vence hoy" : "Recordatorio", titulo, destinatarioReal, cuerpo.toString(),
                        "Rendir ahora"));
    }

    /**
     * Resumen para administradores, en dos vistas de los mismos anticipos: por el ejecutivo a cuyo
     * nombre se pidio y por el usuario que lo registro. Mezclados en una sola tabla no se sabia
     * quien era quien, y quien registra y ademas es ejecutivo salia solo en una de las dos.
     */
    public void resumenAdministrador(String destino, List<AvisoPendientesService.Destinatario> porEjecutivo,
                                     List<AvisoPendientesService.Destinatario> porRegistrador, int gracia,
                                     String ambito, String destinatarioReal) {
        // Los totales, de una sola vista: en la otra son los mismos anticipos.
        long totalRendir = porEjecutivo.stream().mapToLong(AvisoPendientesService.Destinatario::porRendir).sum();
        long totalVencidos = porEjecutivo.stream().mapToLong(p -> p.vencidos(gracia)).sum();
        long totalConfirmar = porEjecutivo.stream().mapToLong(AvisoPendientesService.Destinatario::porConfirmar).sum();

        StringBuilder cuerpo = new StringBuilder();
        cuerpo.append(parrafo("Situación de los anticipos sin cerrar en " + escapar(ambito) + ". Cada persona recibe "
                + "además su propio resumen con el detalle."));
        cuerpo.append(cifras(new String[][] {
                {"Por rendir", String.valueOf(totalRendir)},
                {"Vencidos", String.valueOf(totalVencidos)},
                {"Pago por confirmar", String.valueOf(totalConfirmar)}}));
        cuerpo.append(subtitulo("Por ejecutivo"));
        cuerpo.append(parrafo("A nombre de quien se pidió el anticipo."));
        cuerpo.append(tablaPersonas("Ejecutivo", porEjecutivo, gracia, true));
        cuerpo.append(subtitulo("Por usuario que registra"));
        cuerpo.append(parrafo("Quien lo registró en PayControl o en la Power App, con la cuenta con la que entra. "
                + "Los mismos anticipos de arriba, vistos desde el otro lado."));
        cuerpo.append(tablaPersonas("Usuario", porRegistrador, gracia, false));
        cuerpo.append(parrafo("Como administrador puede confirmar el pago de cualquiera de estos anticipos desde "
                + "Historial y rendición."));

        String asunto = "Pendientes por rendir · " + textoPlano(ambito);
        enviarAviso(destino, asunto, destinatarioReal,
                marco(asunto, "Resumen para administración", "Pendientes por rendir", destinatarioReal,
                        cuerpo.toString(), "Abrir el tablero"));
    }

    /** Correo de la prueba: quien recibiria que, antes de activar nada. */
    public void resumenDeLaPrueba(String destino, List<AvisoPendientesService.Destinatario> personas, int gracia,
                                  boolean completa) {
        StringBuilder cuerpo = new StringBuilder();
        cuerpo.append(parrafo("Esto es lo que saldría al activar los avisos. <strong>No se ha enviado nada a "
                + "ninguna de estas personas.</strong> " + (completa
                ? "Además de este resumen le llegaron todos los correos, cada uno marcado con su destinatario real."
                : "Además de este resumen le llegó un ejemplo real de cada tipo de correo, marcado con su "
                  + "destinatario.")));
        cuerpo.append(cifras(new String[][] {
                {"Destinatarios", String.valueOf(personas.size())},
                {"Anticipos por rendir", String.valueOf(personas.stream().flatMap(p -> p.items().stream())
                        .filter(i -> !i.porConfirmar()).map(AvisoPendientesService.Item::spId).distinct().count())},
                {"Pagos por confirmar", String.valueOf(personas.stream().flatMap(p -> p.items().stream())
                        .filter(AvisoPendientesService.Item::porConfirmar).map(AvisoPendientesService.Item::spId)
                        .distinct().count())}}));
        // Con nombre: se sabe quien es y a que buzon va. Sin nombre: solo se tiene la cuenta con la
        // que registra (…@pe.dpworld.com), sin pareja en persona_alias; el correo llega igual, pero
        // conviene verlos aparte para identificarlos.
        List<AvisoPendientesService.Destinatario> conNombre = personas.stream().filter(p -> !sinNombre(p)).toList();
        List<AvisoPendientesService.Destinatario> sinNombre = personas.stream().filter(CorreoService::sinNombre).toList();
        cuerpo.append(subtitulo("Personas identificadas (" + conNombre.size() + ")"));
        cuerpo.append(parrafo("Una fila por persona: sus dos direcciones de Microsoft (la de la cuenta y la del "
                + "buzón) cuentan como una sola, y el correo va a la del buzón."));
        cuerpo.append(tablaPersonas("Destinatario", conNombre, gracia, true));
        if (!sinNombre.isEmpty()) {
            cuerpo.append(subtitulo("Cuentas sin nombre ni buzón vinculado (" + sinNombre.size() + ")"));
            cuerpo.append(parrafo("Registran anticipos pero no están en el catálogo de ejecutivos, que es de donde "
                    + "salen el nombre y el buzón. El aviso les llega igual a esa cuenta. Se les puede asignar "
                    + "nombre y buzón a mano en Administración → Identidad."));
            cuerpo.append(tablaPersonas("Cuenta", sinNombre, gracia, false));
        }
        cuerpo.append(parrafo("Si todo es correcto, active los avisos desde Administración → Avisos. En ese momento "
                + "sale el primer resumen, con la pregunta por los pagos sin constancia."));
        String asunto = "[PRUEBA] Avisos de pendientes: " + personas.size() + " destinatarios";
        enviarAviso(destino, asunto, null,
                marcoConBanda(asunto, "Prueba de avisos", "Qué saldría al activarlos",
                        banda("<strong>PRUEBA</strong> · Resumen de lo que saldría al activar los avisos. "
                              + "No se ha enviado nada a nadie más que a usted."),
                        cuerpo.toString(), "Abrir Administración"));
    }

    private static boolean sinNombre(AvisoPendientesService.Destinatario p) {
        return p.nombre() == null || p.nombre().isBlank() || p.nombre().equalsIgnoreCase(p.email());
    }

    /** Una fila por persona, de mas a menos pendientes; con nombre y direccion si se conoce el nombre. */
    private String tablaPersonas(String columna, List<AvisoPendientesService.Destinatario> personas, int gracia,
                                 boolean conNombre) {
        List<AvisoPendientesService.Destinatario> orden = new ArrayList<>(personas);
        orden.sort((x, y) -> Long.compare(y.items().size(), x.items().size()));
        StringBuilder filas = new StringBuilder();
        for (AvisoPendientesService.Destinatario p : orden) {
            String quien;
            if (p.email() == null || p.email().isBlank()) {
                quien = escapar(p.nombre()) + "<br><span style=\"color:" + SUAVE
                        + ";font-size:11px;\">sin correo en el catálogo</span>";
            } else if (!conNombre || p.nombre() == null || p.nombre().equalsIgnoreCase(p.email())) {
                quien = escapar(p.email());
            } else {
                quien = escapar(p.nombre()) + "<br><span style=\"color:" + SUAVE + ";font-size:11px;\">"
                        + escapar(p.email()) + "</span>";
            }
            filas.append("<tr>")
                    .append(celda(quien, false, true))
                    .append(celda(String.valueOf(p.porRendir()), true, false))
                    .append(celda(String.valueOf(p.vencidos(gracia)), true, false))
                    .append(celda(String.valueOf(p.porConfirmar()), true, false))
                    .append("</tr>");
        }
        return tabla(new String[] {columna, "Por rendir", "Vencidos", "Por confirmar"}, filas.toString());
    }

    // ---------------------------------------------------------------------------------
    // Rendicion de FFWD (fase 4)
    // ---------------------------------------------------------------------------------

    /** Un archivo tal como lo subio quien rinde: el PDF, la imagen o el ZIP, sin tocar. */
    public record ArchivoRendido(String nombre, String contentType, byte[] contenido) {
    }

    /** La rendicion vista por Contabilidad: lo que leyo la aplicacion y lo que dijo quien rinde. */
    public record DatosRendicion(String numerosFactura, BigDecimal totalFacturado, BigDecimal diferencia,
                                 boolean conDiferencias, String comentario, String rendidoPor) {
    }

    public record EnvioRendicion(List<String> para, List<String> copia, boolean prueba, int adjuntados,
                                 List<String> sinAdjuntar) {
    }

    /**
     * Tope de lo adjuntado, en bytes del archivo. {@code sendMail} de Graph admite peticiones de
     * hasta 4 MB y los adjuntos viajan en base64, que ocupa un tercio mas: 2,8 MB de archivos son
     * unos 3,7 MB en la peticion, con margen para el cuerpo y el logo.
     */
    static final long MAX_BYTES_ADJUNTOS = 2_800_000;

    /**
     * FFWD rinde y cierra: a Contabilidad le llegan las facturas adjuntas y los datos del anticipo.
     *
     * <p>Lo que no cabe en el tope de Graph no se adjunta, pero se nombra en el correo: esta en los
     * adjuntos del anticipo en SharePoint. Un correo que no sale porque un ZIP pesa demasiado seria
     * peor que uno que dice que falta ese ZIP.
     */
    public EnvioRendicion rendicionFfwd(Anticipo a, List<ArchivoRendido> archivos, DatosRendicion r) {
        PaycontrolProperties.Correo cfg = props.correo();
        List<String> para = limpias(cfg.rendicionFfwdPara());
        List<String> copia = limpias(cfg.rendicionFfwdCopia());
        String pruebaA = cfg.rendicionFfwdPruebaA() == null ? "" : cfg.rendicionFfwdPruebaA().trim();
        boolean prueba = !pruebaA.isEmpty();

        List<GraphMailClient.Adjunto> adjuntos = new ArrayList<>();
        List<String> sinAdjuntar = new ArrayList<>();
        StringBuilder lista = new StringBuilder();
        long acumulado = 0;
        for (ArchivoRendido f : archivos) {
            boolean cabe = acumulado + f.contenido().length <= MAX_BYTES_ADJUNTOS;
            if (cabe) {
                acumulado += f.contenido().length;
                adjuntos.add(new GraphMailClient.Adjunto(f.nombre(),
                        f.contentType() == null ? "application/octet-stream" : f.contentType(), f.contenido()));
            } else {
                sinAdjuntar.add(f.nombre());
            }
            lista.append("<tr>")
                    .append(celda(escapar(f.nombre()), false, false))
                    .append(celda(escapar(tamano(f.contenido().length)), false, false))
                    .append(celda(cabe ? "Adjunto"
                            : "<span style=\"color:#b3261e;font-weight:600;\">No adjuntado por tamaño</span>",
                            true, false))
                    .append("</tr>");
        }
        if (logo != null) {
            adjuntos.add(new GraphMailClient.Adjunto("dpworld-logo.png", "image/png", logo, CID_LOGO));
        }

        String codigo = a.getCodigoAnticipo() == null ? "#" + a.getSpId() : a.getCodigoAnticipo();
        String simbolo = a.getMoneda() == null ? "" : a.getMoneda() + " ";
        String importe = a.getImporte() == null ? "—" : simbolo + moneda(a.getImporte());
        String facturado = r.totalFacturado() == null ? "—" : simbolo + moneda(r.totalFacturado());

        StringBuilder cuerpo = new StringBuilder();
        cuerpo.append(parrafo("Se rindió un anticipo de FFWD. Queda <strong>Rendido a contabilidad</strong> "
                + "en SharePoint y su expediente cerrado; las facturas van adjuntas."));
        cuerpo.append(cifras(new String[][] {
                {"Código", codigo},
                {"Importe del anticipo", importe},
                {"Total facturado", facturado}}));
        if (r.conDiferencias()) {
            cuerpo.append("<div style=\"background:#fff4e0;border:1px solid #f0d9a8;border-radius:6px;padding:10px 14px;"
                    + "font-size:13px;color:#6b4e00;margin:0 0 12px;\"><strong>Rendido con diferencias.</strong> "
                    + "La lectura de las facturas no cuadró con el anticipo"
                    + (r.diferencia() == null ? "" : " (diferencia " + escapar(simbolo + moneda(r.diferencia().abs())) + ")")
                    + " y quien rinde confirmó igualmente.</div>");
        }

        StringBuilder rendicion = new StringBuilder();
        fila(rendicion, "Rendido por", r.rendidoPor());
        fila(rendicion, "Fecha de rendición", FORMATO.format(java.time.Instant.now().atZone(zona)));
        fila(rendicion, "Nº de factura", r.numerosFactura());
        fila(rendicion, "Comentario", r.comentario());
        cuerpo.append(bloque("Rendición", rendicion.toString()));

        StringBuilder operacion = new StringBuilder();
        fila(operacion, "Fecha de registro", a.getFecha() == null ? null : FORMATO.format(a.getFecha().atZone(zona)));
        fila(operacion, "Solicitante", a.getSolicitante());
        fila(operacion, "Usuario que registra", a.getEmailUsuario());
        fila(operacion, "Área", a.getArea() == null ? a.getAreaGeneral() : a.getArea());
        fila(operacion, "Sede", a.getSede());
        fila(operacion, "Concepto", a.getConcepto());
        fila(operacion, "Tipo de operación", a.getTipoOperacion());
        fila(operacion, "Cliente", a.getCliente());
        fila(operacion, "BL / Referencia", a.getReferenciaBl());
        fila(operacion, "BK / Línea de budget", a.getReferenciaBk());
        cuerpo.append(bloque("Datos del anticipo", operacion.toString()));

        StringBuilder pago = new StringBuilder();
        fila(pago, "Beneficiario", a.getRazonSocial());
        fila(pago, "RUC del beneficiario", a.getRucBeneficiario());
        fila(pago, "Número de cuenta o código de pago", a.getCuentaCorriente());
        fila(pago, "Importe", importe);
        cuerpo.append(bloque("Datos de pago", pago.toString()));

        cuerpo.append(subtitulo("Archivos rendidos"));
        cuerpo.append(tabla(new String[] {"Archivo", "Tamaño", ""}, lista.toString()));
        if (!sinAdjuntar.isEmpty()) {
            cuerpo.append(parrafo("<span style=\"color:" + SUAVE + ";\">Los archivos no adjuntados superan el "
                    + "límite de un correo; están entre los adjuntos del anticipo en SharePoint.</span>"));
        }

        String asunto = "Rendición FFWD · " + textoPlano(codigo) + " · " + textoPlano(a.getRazonSocial())
                + " · " + textoPlano(importe);
        String banda = !prueba ? "" : banda("<strong>PRUEBA</strong> · Este correo le llegaría a <strong>"
                + escapar(String.join(", ", para)) + "</strong>"
                + (copia.isEmpty() ? "" : " con copia a " + escapar(String.join(", ", copia)))
                + ". No se ha enviado a esas personas.");
        String html = marcoConBanda(asunto, "Rendición FFWD", "Anticipo rendido a contabilidad", banda,
                cuerpo.toString(), "Abrir PayControl");

        List<String> destino = prueba ? List.of(pruebaA) : para;
        List<String> cc = prueba ? List.of() : copia;
        mail.enviar(destino, cc, prueba ? "[PRUEBA] " + asunto : asunto, html, adjuntos);
        log.info("Rendicion FFWD {} enviada{}: {} adjunto(s), {} sin adjuntar", codigo,
                prueba ? " (prueba, a " + pruebaA + ")" : "", adjuntos.size() - (logo == null ? 0 : 1),
                sinAdjuntar.size());
        return new EnvioRendicion(destino, cc, prueba, archivos.size() - sinAdjuntar.size(), sinAdjuntar);
    }

    private static List<String> limpias(List<String> direcciones) {
        return direcciones == null ? List.of()
                : direcciones.stream().filter(d -> d != null && !d.isBlank()).map(String::trim).distinct().toList();
    }

    private static String tamano(long bytes) {
        if (bytes < 1024 * 1024) {
            return Math.max(1, Math.round(bytes / 1024.0)) + " KB";
        }
        return String.format(Locale.ROOT, "%.1f MB", bytes / (1024.0 * 1024.0));
    }

    /** Titulo y filas etiqueta–valor dentro del cuerpo de un aviso. */
    private static String bloque(String titulo, String filas) {
        if (filas.isEmpty()) {
            return "";
        }
        return subtitulo(titulo) + "<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" "
                + "style=\"font-size:13px;color:" + TEXTO + ";margin-bottom:6px;\">" + filas + "</table>";
    }

    private void enviarAviso(String destino, String asunto, String destinatarioReal, String html) {
        String conPrueba = destinatarioReal == null ? asunto : "[PRUEBA → " + destinatarioReal + "] " + asunto;
        List<GraphMailClient.Adjunto> incrustados = logo == null ? List.of()
                : List.of(new GraphMailClient.Adjunto("dpworld-logo.png", "image/png", logo, CID_LOGO));
        mail.enviar(List.of(destino), List.of(), conPrueba, html, incrustados);
    }

    /**
     * Estructura comun de los avisos: cabecera de marca, aviso de prueba si lo es, titulo, cuerpo,
     * boton hacia la aplicacion y pie con el logo. Mismo diseño que la constancia de registro.
     */
    private String marco(String preheader, String etiqueta, String titulo, String destinatarioReal, String cuerpo,
                         String textoBoton) {
        return marcoConBanda(preheader, etiqueta, titulo, destinatarioReal == null ? "" : banda("<strong>PRUEBA</strong> · "
                + "Este correo le llegaría a <strong>" + escapar(destinatarioReal) + "</strong>. No se ha enviado a "
                + "esa persona."), cuerpo, textoBoton);
    }

    /** Franja amarilla bajo la cabecera: marca todo correo de prueba, lo reciba quien lo reciba. */
    private static String banda(String html) {
        return """
                <tr><td style="background:#fff4e0;border-bottom:1px solid #f0d9a8;padding:10px 28px;
                               font-size:12px;color:#6b4e00;">%s</td></tr>
                """.formatted(html);
    }

    private String marcoConBanda(String preheader, String etiqueta, String titulo, String prueba, String cuerpo,
                                 String textoBoton) {
        return marcoConBanda(preheader, etiqueta, titulo, prueba, cuerpo, textoBoton, props.correo().urlAplicacion());
    }

    private String marcoConBanda(String preheader, String etiqueta, String titulo, String prueba, String cuerpo,
                                 String textoBoton, String url) {
        return """
                <!DOCTYPE html>
                <html lang="es"><head><meta charset="utf-8">
                <meta name="viewport" content="width=device-width,initial-scale=1"></head>
                <body style="margin:0;padding:0;background:#f2f4f7;">
                  <div style="display:none;max-height:0;overflow:hidden;opacity:0;">%s</div>
                  <table role="presentation" width="100%%" cellpadding="0" cellspacing="0"
                         style="background:#f2f4f7;padding:24px 12px;">
                    <tr><td align="center">
                      <table role="presentation" width="640" cellpadding="0" cellspacing="0"
                             style="width:640px;max-width:100%%;background:#ffffff;border:1px solid %s;
                                    border-radius:6px;overflow:hidden;font-family:'Segoe UI',Arial,Helvetica,sans-serif;">
                        <tr><td style="background:%s;padding:26px 28px 22px;">
                          <div style="color:#ffffff;font-size:30px;font-weight:300;letter-spacing:1.4px;line-height:1.1;">
                            PayControl</div>
                          <div style="color:#b9d1ea;font-size:12px;margin-top:6px;letter-spacing:.4px;">
                            DP World Logistics · Solicitudes de anticipo</div>
                        </td></tr>
                        %s
                        <tr><td style="padding:26px 28px 6px;">
                          <div style="font-size:12px;color:%s;text-transform:uppercase;letter-spacing:.6px;">%s</div>
                          <h1 style="margin:6px 0 0;font-size:21px;line-height:1.3;color:%s;font-weight:600;">%s</h1>
                        </td></tr>
                        <tr><td style="padding:10px 28px 0;">%s</td></tr>
                        <tr><td style="padding:22px 28px 28px;">
                          <a href="%s" style="display:inline-block;background:%s;color:#ffffff;text-decoration:none;
                             font-size:14px;font-weight:600;padding:12px 22px;border-radius:6px;">%s</a>
                        </td></tr>
                        <tr><td style="background:#f7f9fb;border-top:1px solid %s;padding:26px 28px 24px;text-align:center;">
                          <img src="cid:%s" alt="DP World" width="92" height="92"
                               style="display:inline-block;width:92px;height:92px;border:0;outline:none;">
                          <div style="margin-top:12px;font-size:13px;color:%s;font-weight:600;letter-spacing:.3px;">
                            PayControl · DP World Logistics</div>
                          <div style="margin-top:8px;font-size:11px;color:%s;line-height:1.7;">
                            Mensaje automático. No responda a este correo; para cualquier consulta
                            escriba al área correspondiente.<br>© %s DP World Logistics. Uso interno.</div>
                        </td></tr>
                      </table>
                    </td></tr>
                  </table>
                </body></html>
                """.formatted(escapar(preheader), BORDE, AZUL, prueba, SUAVE, escapar(etiqueta), TEXTO,
                escapar(titulo), cuerpo, escapar(url), AZUL, escapar(textoBoton), BORDE, CID_LOGO, TEXTO, SUAVE,
                java.time.Year.now(zona).getValue());
    }

    /**
     * Filas de anticipos que caben en un correo.
     *
     * <p>Quien registra en nombre de muchos ejecutivos puede tener cientos: la prueba del 23/09
     * dio 402 filas y 250 KB para una sola persona. Un correo asi no se lee, y Gmail lo recorta a
     * partir de 102 KB. Se ensenan los mas antiguos —los mas urgentes— y se dice cuantos quedan.
     */
    static final int MAX_FILAS_CORREO = 20;

    private String tablaAnticipos(List<AvisoPendientesService.Item> todos, int gracia) {
        List<AvisoPendientesService.Item> items = todos.stream()
                .sorted((x, y) -> Integer.compare(y.dias(), x.dias()))
                .limit(MAX_FILAS_CORREO)
                .toList();
        // Outlook en la web descarta white-space:nowrap y partia «EM0001-08-25» por el guion,
        // «US$ 4,222.97» por el espacio y «404 · vencido» en dos lineas (26/09/2026). Los caracteres
        // que no se parten —guion U+2011 y espacio duro— no los quita ningun cliente. «Vencido» ya
        // no se escribe en cada fila: el rojo lo dice y la nota de debajo lo explica.
        boolean hayVencidos = false;
        StringBuilder filas = new StringBuilder();
        for (AvisoPendientesService.Item i : items) {
            boolean vencido = !i.porConfirmar() && i.dias() > gracia;
            hayVencidos |= vencido;
            String codigo = escapar(i.codigo() == null ? "#" + i.spId() : i.codigo()).replace("-", "‑");
            String importe = escapar((i.moneda() == null ? "" : i.moneda() + " ")
                    + (i.importe() == null ? "—" : moneda(i.importe()))).replace(" ", "&nbsp;");
            filas.append("<tr>")
                    .append("<td nowrap style=\"padding:8px 6px;border-bottom:1px solid " + BORDE
                            + ";font-weight:600;white-space:nowrap;vertical-align:top;\">" + codigo + "</td>")
                    .append(celda(escapar(i.beneficiario()), false, false))
                    .append("<td nowrap style=\"padding:8px 6px;border-bottom:1px solid " + BORDE
                            + ";text-align:right;white-space:nowrap;vertical-align:top;\">" + importe + "</td>")
                    .append("<td nowrap style=\"padding:8px 6px;border-bottom:1px solid " + BORDE
                            + ";text-align:right;white-space:nowrap;vertical-align:top;"
                            + (vencido ? "color:#b3261e;font-weight:700;" : "") + "\">" + i.dias() + "</td>")
                    .append("</tr>");
        }
        String resto = todos.size() <= MAX_FILAS_CORREO ? ""
                : parrafo("<span style=\"color:" + SUAVE + ";\">… y " + (todos.size() - MAX_FILAS_CORREO)
                  + " más. Aquí van los " + MAX_FILAS_CORREO + " más antiguos; la lista completa está en PayControl, "
                  + "en Historial y rendición.</span>");
        String nota = !hayVencidos ? ""
                : parrafo("<span style=\"color:" + SUAVE + ";font-size:12px;\">Días desde el registro. En "
                  + "<strong style=\"color:#b3261e;\">rojo</strong>, los que pasaron los " + gracia
                  + " días de gracia.</span>");
        return tabla(new String[] {"Código", "Beneficiario", "Importe", "Días"}, filas.toString()) + nota + resto;
    }

    private static String tabla(String[] cabeceras, String filas) {
        StringBuilder cab = new StringBuilder();
        for (int i = 0; i < cabeceras.length; i++) {
            cab.append("<th style=\"padding:8px 6px;border-bottom:2px solid ").append(BORDE)
                    .append(";font-size:11px;text-transform:uppercase;letter-spacing:.5px;color:").append(SUAVE)
                    .append(";text-align:").append(i == 0 || i == 1 ? "left" : "right").append(";font-weight:600;\">")
                    .append(escapar(cabeceras[i])).append("</th>");
        }
        return "<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" "
                + "style=\"font-size:13px;color:" + TEXTO + ";margin:6px 0 14px;\"><tr>" + cab + "</tr>" + filas + "</table>";
    }

    private static String celda(String html, boolean derecha, boolean fuerte) {
        return "<td style=\"padding:8px 6px;border-bottom:1px solid " + BORDE + ";text-align:"
                + (derecha ? "right;white-space:nowrap" : "left") + ";" + (fuerte ? "font-weight:600;" : "")
                + "vertical-align:top;\">" + html + "</td>";
    }

    private static String cifras(String[][] pares) {
        StringBuilder celdas = new StringBuilder();
        for (String[] p : pares) {
            celdas.append("<td style=\"padding:12px 14px;background:").append(AZUL_CLARO).append(";border:1px solid ")
                    .append(BORDE).append(";border-radius:6px;\">")
                    .append("<div style=\"font-size:11px;color:").append(SUAVE)
                    .append(";text-transform:uppercase;letter-spacing:.5px;\">").append(escapar(p[0])).append("</div>")
                    .append("<div style=\"font-size:22px;font-weight:700;color:").append(AZUL).append(";margin-top:2px;\">")
                    .append(escapar(p[1])).append("</div></td><td style=\"width:8px;\"></td>");
        }
        return "<table role=\"presentation\" cellpadding=\"0\" cellspacing=\"0\" style=\"margin:10px 0 16px;\"><tr>"
                + celdas + "</tr></table>";
    }

    private static String subtitulo(String texto) {
        return "<div style=\"font-size:12px;color:" + SUAVE + ";text-transform:uppercase;letter-spacing:.6px;"
                + "border-bottom:1px solid " + BORDE + ";padding-bottom:6px;margin:16px 0 8px;\">" + escapar(texto) + "</div>";
    }

    /** Parrafo del cuerpo. Admite marcado propio (negritas): nunca recibe texto del usuario sin escapar. */
    private static String parrafo(String html) {
        return "<p style=\"margin:8px 0;font-size:14px;line-height:1.6;color:" + TEXTO + ";\">" + html + "</p>";
    }

    // ---------------------------------------------------------------------------------
    // Plantilla
    // ---------------------------------------------------------------------------------

    private String plantillaConfirmacion(Anticipo a, String banda) {
        return plantillaConfirmacion(a).replace("<!--BANDA-->", banda == null ? "" : banda);
    }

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
                        <!--BANDA-->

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
