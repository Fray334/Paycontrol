package com.dpworld.paycontrol.service;

import com.dpworld.paycontrol.config.PaycontrolProperties;
import com.dpworld.paycontrol.domain.Anticipo;
import com.dpworld.paycontrol.graph.SharePointListClient;
import com.dpworld.paycontrol.repo.AnticipoRepository;
import com.dpworld.paycontrol.repo.CatalogoRepository;
import com.dpworld.paycontrol.security.AuditService;
import com.dpworld.paycontrol.security.AuthenticatedUser;
import com.dpworld.paycontrol.web.dto.SolicitudAnticipoRequest;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Orquesta el registro de una solicitud de anticipo. Es el equivalente completo del flujo
 * 'Solicitud de anticipo 1.0'.
 *
 * <p>El orden importa y no es arbitrario:
 * <ol>
 *   <li>se comprueba que el usuario no tenga pendientes de rendicion;</li>
 *   <li>se validan los valores contra los catalogos y se derivan los campos automaticos;</li>
 *   <li>se crea el elemento en SharePoint, que es quien asigna el ID;</li>
 *   <li>con ese ID se calcula el codigo de anticipo y se resuelven aprobadores e Integral;</li>
 *   <li>se refleja en el espejo local y se envia la confirmacion.</li>
 * </ol>
 *
 * <p>Los pasos posteriores a la creacion se aplican en el mejor esfuerzo: si falla la
 * resolucion del Integral o el correo, la solicitud ya existe y no debe perderse. Lo que si
 * aborta la operacion es cualquier fallo antes o durante el alta.
 */
@Service
public class SolicitudService {

    private static final Logger log = LoggerFactory.getLogger(SolicitudService.class);

    private static final String ESTADO_INICIAL = "Pendiente";
    private static final String STATUS_APROBACION_INICIAL = "Pending Approval";
    private static final String SIN_DATO = "No aplica";

    private final CatalogoRepository catalogos;
    private final SharePointListClient listClient;
    private final CodigoAnticipoService codigos;
    private final AprobadoresService aprobadores;
    private final IntegralEnSegundoPlano integralEnSegundoPlano;
    private final CorreoService correos;
    private final BloqueoService bloqueos;
    private final AnticipoRepository anticipos;
    private final AuditService audit;
    private final PaycontrolProperties props;
    private final FacturaService facturas;
    private final com.dpworld.paycontrol.graph.SharePointRestClient sharePointRest;
    private final DocumentoService documentos;

    public SolicitudService(CatalogoRepository catalogos,
                            SharePointListClient listClient,
                            CodigoAnticipoService codigos,
                            AprobadoresService aprobadores,
                            IntegralEnSegundoPlano integralEnSegundoPlano,
                            CorreoService correos,
                            BloqueoService bloqueos,
                            AnticipoRepository anticipos,
                            AuditService audit,
                            PaycontrolProperties props,
                            FacturaService facturas,
                            com.dpworld.paycontrol.graph.SharePointRestClient sharePointRest,
                            DocumentoService documentos) {
        this.facturas = facturas;
        this.sharePointRest = sharePointRest;
        this.documentos = documentos;
        this.catalogos = catalogos;
        this.listClient = listClient;
        this.codigos = codigos;
        this.aprobadores = aprobadores;
        this.integralEnSegundoPlano = integralEnSegundoPlano;
        this.correos = correos;
        this.bloqueos = bloqueos;
        this.anticipos = anticipos;
        this.audit = audit;
        this.props = props;
    }

    public record Resultado(long spId, String codigoAnticipo, String integral, Instant fecha,
                            List<String> aprobadores) {
    }

    public Resultado registrar(SolicitudAnticipoRequest req, AuthenticatedUser usuario) {

        // Cada paso se cronometra y se registra en una sola linea, tambien si alguno falla: sin
        // medirlo, "el envio tarda" no dice si el tiempo se va en SharePoint, en el libro de
        // Excel del Integral o en la base de datos, y optimizar a ciegas rompe lo que funciona.
        Map<String, Long> tiempos = new LinkedHashMap<>();
        long tTotal = System.nanoTime();
        try {
            // 1. Nadie con pendientes de rendicion propios puede seguir solicitando. Los del
            //    ejecutivo elegido no cuentan aqui: bloquean a quien puede rendirlos, no a un tercero.
            long t = System.nanoTime();
            bloqueos.exigirPuedeSolicitar(usuario.email());
            tiempos.put("bloqueo", ms(t));

            // 2. Validacion contra catalogos y derivacion de campos automaticos.
            t = System.nanoTime();
            DatosValidados datos = validarYDerivar(req, usuario, tiempos);
            tiempos.put("validacion", ms(t));

            // 3. Alta en SharePoint: es quien asigna el ID que gobierna todo lo demas.
            t = System.nanoTime();
            long spId = listClient.crearAnticipo(datos.campos());
            tiempos.put("alta", ms(t));

            // 4. Enriquecimiento posterior. Ninguno de estos pasos debe invalidar el alta.
            t = System.nanoTime();
            String codigo = calcularCodigo(datos, spId);
            tiempos.put("codigo", ms(t));

            t = System.nanoTime();
            aplicarActualizaciones(spId, codigo, datos);
            tiempos.put("actualizacion", ms(t));

            // 5. Espejo local y notificacion.
            t = System.nanoTime();
            // El Integral aun no se conoce: lo escribe IntegralEnSegundoPlano en cuanto lo encuentra.
            Anticipo espejo = guardarEspejo(spId, codigo, null, datos, usuario);
            tiempos.put("espejo", ms(t));

            t = System.nanoTime();
            correos.confirmacionSolicitud(espejo, datos.copiaCorreo());
            tiempos.put("correo", ms(t));

            audit.ok(usuario.email(), "SOLICITUD_CREADA", "anticipo/" + spId, Map.of(
                    "codigo", codigo == null ? "" : codigo,
                    "importe", datos.importe(),
                    "moneda", datos.moneda(),
                    "area", datos.areaEtiqueta() == null ? "" : datos.areaEtiqueta()));

            // 6. El Integral se busca despues de responder. La consulta al libro de Excel era el
            //    77 % del envio (7,7 s de 10 medidos); el resto de pasos cabe en un par de segundos.
            //    Se le pasan las dos referencias: el tipo de operacion solo decide cual va primero.
            integralEnSegundoPlano.completar(spId, datos.referenciaBl(), datos.referenciaBk(),
                    datos.exportacion());

            return new Resultado(spId, codigo, null, datos.fecha(), datos.cadena().correos());
        } finally {
            log.info("Tiempos del envio (ms): total={} {}", ms(tTotal), tiempos);
        }
    }

    // ---------------------------------------------------------------------------------
    // Anticipo directo: la factura viaja con la solicitud
    // ---------------------------------------------------------------------------------

    /**
     * @param resultado el anticipo creado; nulo si faltaba confirmar diferencias
     * @param analisis  lo leido en las facturas, para ensenarlo en ambos casos
     * @param avisos    lo que se hizo a medias (un adjunto que no subio), para decirlo en pantalla
     */
    public record ResultadoDirecto(Resultado resultado, FacturaService.Analisis analisis, List<String> avisos) {
    }

    /**
     * Registra un anticipo directo: la factura se sube al pedirlo, no al rendir.
     *
     * <p>El orden de escritura en SharePoint es deliberado (decision del 26/09/2026): los campos,
     * despues los adjuntos y por ultimo el codigo y los aprobadores. El flujo de aprobacion se
     * dispara «cuando se modifica un elemento»; si los adjuntos llegaran despues de los
     * aprobadores, saldria una segunda aprobacion.
     *
     * <p>Queda «Pendiente», no «Enviado a costos» como lo deja la Power App: a Costos va cuando
     * llega {@code pdf_generado} (EnvioDirectoService).
     *
     * @param confirmado el usuario ya vio las diferencias y quiere registrar de todos modos
     */
    public ResultadoDirecto registrarDirecto(SolicitudAnticipoRequest req, List<org.springframework.web.multipart.MultipartFile> archivos,
                                             boolean confirmado, String comentario, AuthenticatedUser usuario) {
        if (!req.esDirecto()) {
            throw new ReglaNegocioException("tipoAnticipo", "Esta vía es solo para anticipos directos");
        }
        Map<String, Long> tiempos = new LinkedHashMap<>();
        long tTotal = System.nanoTime();
        try {
            bloqueos.exigirPuedeSolicitar(usuario.email());
            DatosValidados datos = validarYDerivar(req, usuario, tiempos);

            long t = System.nanoTime();
            FacturaService.LecturaPrevia lectura = facturas.leerAntesDeRegistrar(archivos, datos.importe(),
                    datos.moneda(), datos.referenciaBl(), datos.referenciaBk(), confirmado, comentario);
            tiempos.put("lectura", ms(t));
            if (lectura.analisis().requiereConfirmacion() && !confirmado) {
                audit.ok(usuario.email(), "SOLICITUD_DIRECTO_DIFERENCIAS", null,
                        Map.of("discrepancias", lectura.analisis().discrepancias().size()));
                return new ResultadoDirecto(null, lectura.analisis(), List.of());
            }

            // 1. Campos, con lo leido de la factura.
            Map<String, Object> campos = new LinkedHashMap<>(datos.campos());
            campos.put("Observaciones", lectura.observaciones());
            campos.put("NFactura", lectura.numerosFactura());
            campos.put("factura_subida", true);
            t = System.nanoTime();
            long spId = listClient.crearAnticipo(campos);
            tiempos.put("alta", ms(t));

            // 2. Adjuntos, antes que los aprobadores.
            t = System.nanoTime();
            List<String> avisos = new java.util.ArrayList<>();
            for (FacturaService.DocumentoListo d : lectura.documentos()) {
                try {
                    sharePointRest.adjuntar(spId, d.nombre(), d.contenido());
                } catch (Exception e) {
                    log.error("Anticipo directo {}: no se pudo adjuntar {}: {}", spId, d.nombre(), e.getMessage());
                    avisos.add("No se pudo adjuntar «" + d.nombre() + "». Adjúntelo al enviarlo a Costos.");
                }
            }
            tiempos.put("adjuntos", ms(t));

            // 3. Codigo y aprobadores: esta modificacion es la que dispara la aprobacion.
            t = System.nanoTime();
            String codigo = calcularCodigo(datos, spId);
            aplicarActualizaciones(spId, codigo, datos);
            tiempos.put("aprobadores", ms(t));

            Anticipo espejo = guardarEspejo(spId, codigo, null, datos, usuario);
            espejo.setObservaciones(lectura.observaciones());
            espejo.setNFactura(lectura.numerosFactura());
            espejo.setFacturaSubida(true);
            espejo = anticipos.save(espejo);
            try {
                documentos.repasarCatalogo(spId);
            } catch (Exception e) {
                log.warn("No se pudo catalogar los adjuntos del anticipo directo {}: {}", spId, e.getMessage());
            }
            correos.confirmacionSolicitud(espejo, datos.copiaCorreo());

            audit.ok(usuario.email(), "SOLICITUD_CREADA", "anticipo/" + spId, Map.of(
                    "codigo", codigo == null ? "" : codigo,
                    "importe", datos.importe(),
                    "moneda", datos.moneda(),
                    "tipo", SolicitudAnticipoRequest.ANTICIPO_DIRECTO,
                    "facturas", lectura.documentos().size(),
                    "confirmadoConDiferencias", confirmado && lectura.analisis().requiereConfirmacion()));
            integralEnSegundoPlano.completar(spId, datos.referenciaBl(), datos.referenciaBk(), datos.exportacion());

            return new ResultadoDirecto(new Resultado(spId, codigo, null, datos.fecha(), datos.cadena().correos()),
                    lectura.analisis(), avisos);
        } finally {
            log.info("Tiempos del anticipo directo (ms): total={} {}", ms(tTotal), tiempos);
        }
    }

    // ---------------------------------------------------------------------------------
    // Validacion y derivacion
    // ---------------------------------------------------------------------------------

    private record DatosValidados(Map<String, Object> campos, String areaGeneralClave, String areaEtiqueta,
                                  String claveAprobacion, String concepto, String razonSocial, String ruc,
                                  String cuenta, String moneda, BigDecimal importe, String tipoOperacion,
                                  String referenciaBl, String referenciaBk, String cliente,
                                  String asumeLogistics, String solicitante, Instant fecha,
                                  AprobadoresService.Cadena cadena, List<String> copiaCorreo,
                                  boolean exportacion, String sede, String tipoAnticipo) {
    }

    private DatosValidados validarYDerivar(SolicitudAnticipoRequest req, AuthenticatedUser usuario,
                                            Map<String, Long> tiempos) {

        CatalogoRepository.AreaGeneral areaGeneral = catalogos.areaGeneral(req.areaGeneral())
                .orElseThrow(() -> new ReglaNegocioException("areaGeneral", "El área general no existe"));

        // FFWD todavia no tiene anticipos directos (decision del 26/09/2026): siempre pago por
        // anticipo hasta que se defina como serian.
        if (ExpedienteService.AREA_FFWD.equalsIgnoreCase(areaGeneral.etiqueta()) && req.esDirecto()) {
            throw new ReglaNegocioException("tipoAnticipo", "FFWD no admite anticipos directos por ahora");
        }

        String areaEtiqueta = null;
        String claveAprobacion;
        if (areaGeneral.requiereSubarea()) {
            if (req.area() == null || req.area().isBlank()) {
                throw new ReglaNegocioException("area", "Debe seleccionar el área a la que pertenece");
            }
            CatalogoRepository.Area area = catalogos.area(areaGeneral.clave(), req.area())
                    .orElseThrow(() -> new ReglaNegocioException("area",
                            "El área seleccionada no pertenece a " + areaGeneral.etiqueta()));
            areaEtiqueta = area.etiqueta();
            claveAprobacion = area.claveAprobacion();
        } else {
            List<CatalogoRepository.Area> areas = catalogos.areasDe(areaGeneral.clave());
            if (areas.isEmpty()) {
                throw new ReglaNegocioException("area", "El área general no tiene subáreas configuradas");
            }
            areaEtiqueta = areas.get(0).etiqueta();
            claveAprobacion = areas.get(0).claveAprobacion();
        }

        CatalogoRepository.Concepto concepto = catalogos.concepto(areaGeneral.clave(), req.concepto())
                .orElseThrow(() -> new ReglaNegocioException("concepto",
                        "El concepto no está disponible para esta área"));

        String conceptoEfectivo = req.conceptoEfectivo(concepto.permiteTextoLibre());
        if (conceptoEfectivo == null || conceptoEfectivo.isBlank()) {
            throw new ReglaNegocioException("concepto", "Debe indicar el concepto del pago");
        }
        if (!concepto.permiteTextoLibre() && req.conceptoPersonalizado() != null
                && !req.conceptoPersonalizado().isBlank()) {
            throw new ReglaNegocioException("conceptoPersonalizado",
                    "Este concepto no admite texto libre");
        }

        // El beneficiario debe existir: el RUC y la cuenta salen del maestro, no del cliente.
        CatalogoRepository.Beneficiario beneficiario = catalogos.beneficiarioPorTitulo(req.razonSocial())
                .orElseThrow(() -> new ReglaNegocioException("razonSocial",
                        "El beneficiario no está registrado en la lista de cuentas bancarias"));

        String cuenta;
        if (beneficiario.tieneCuentaRegistrada()) {
            // Si hay cuenta registrada manda el maestro, aunque el cliente envie otra cosa.
            cuenta = beneficiario.cuentaBancaria();
        } else if (req.cuentaCorriente() != null && !req.cuentaCorriente().isBlank()) {
            cuenta = req.cuentaCorriente().trim();
        } else {
            cuenta = "Según Oracle";
        }

        if (req.cliente() != null && !req.cliente().isBlank()
                && !catalogos.existeValor("CLIENTE", req.cliente())) {
            throw new ReglaNegocioException("cliente", "El cliente indicado no está en el catálogo");
        }

        boolean formularioCompleto = "COMPLETO".equalsIgnoreCase(areaGeneral.formulario());
        String tipoOperacion = req.tipoOperacion() == null || req.tipoOperacion().isBlank()
                ? SIN_DATO
                : req.tipoOperacion().trim();
        if (formularioCompleto && SIN_DATO.equals(tipoOperacion)) {
            throw new ReglaNegocioException("tipoOperacion", "Debe indicar el tipo de operación");
        }

        // La columna de SharePoint admite vacio por los registros que sigue creando la Power App,
        // pero lo que nace aqui lleva siempre sede: es un filtro de las bandejas.
        if (req.sede() == null || req.sede().isBlank()) {
            throw new ReglaNegocioException("sede", "Debe indicar la sede");
        }
        String sede = req.sede().trim();
        if (!Sedes.OPCIONES.contains(sede)) {
            throw new ReglaNegocioException("sede", "La sede indicada no existe");
        }

        boolean exportacion = "Exportación".equalsIgnoreCase(tipoOperacion);
        if (exportacion && (req.referenciaBk() == null || req.referenciaBk().isBlank())) {
            throw new ReglaNegocioException("referenciaBk",
                    "El BK es obligatorio cuando la operación es de exportación");
        }

        // La fecha es del servidor, en UTC. El cliente no puede antedatar una solicitud.
        Instant fecha = Instant.now();

        // Se mide aparte porque puede esconder un ensureUser remoto por cada aprobador que
        // aun no este en cache: sin separarlo, ese coste pareceria validacion de catalogos.
        long tAprobadores = System.nanoTime();
        AprobadoresService.Cadena cadena =
                aprobadores.resolver(req.solicitante(), claveAprobacion, req.importe());
        tiempos.put("aprobadores", ms(tAprobadores));

        // Email_usuario y Email_agencia proceden del token, nunca del cuerpo de la peticion.
        String email = usuario.email().toLowerCase(Locale.ROOT);

        Map<String, Object> campos = new LinkedHashMap<>();
        campos.put("Title", beneficiario.titulo());
        campos.put("RazonSocial", beneficiario.titulo());
        campos.put("RucBeneficiario", beneficiario.ruc());
        campos.put("Solicitante", req.solicitante().trim());
        campos.put("Concepto", conceptoEfectivo);
        campos.put("Moneda", req.moneda());
        campos.put("Importe", req.importe());
        campos.put("CuentaCorriente", cuenta);
        campos.put("Referencia", req.referenciaBl().trim());
        campos.put("REFERENCIA_BK", vacioComoNoAplica(req.referenciaBk()));
        campos.put("Cliente", vacioComoNoAplica(req.cliente()));
        campos.put("Fecha", fecha.toString());
        campos.put("Email_usuario", email);
        campos.put("Email_agencia", email);
        campos.put("Asume_Logistics", req.asumeLogistics());
        campos.put("Area_general", areaGeneral.etiqueta());
        campos.put("Area", areaEtiqueta);
        campos.put("factura_subida", false);
        campos.put("pdf_generado", false);
        campos.put("constancia_enviada", false);
        campos.put("decision_tomada", 0);
        campos.put("Estado", ESTADO_INICIAL);
        campos.put("Status_aprob", STATUS_APROBACION_INICIAL);
        if (!SIN_DATO.equals(tipoOperacion)) {
            campos.put("Tipodeoperaci_x00f3_n", tipoOperacion);
        }
        campos.put("Sede", sede);

        String tipoAnticipo = req.esDirecto() ? SolicitudAnticipoRequest.ANTICIPO_DIRECTO
                : SolicitudAnticipoRequest.PAGO_POR_ANTICIPO;
        campos.put("Tipo_anticipo", tipoAnticipo);

        List<String> copia = cadena.ejecutivoEmail().map(List::of).orElse(List.of());

        return new DatosValidados(campos, areaGeneral.clave(), areaEtiqueta, claveAprobacion,
                conceptoEfectivo, beneficiario.titulo(), beneficiario.ruc(), cuenta, req.moneda(),
                req.importe(), tipoOperacion, req.referenciaBl().trim(), req.referenciaBk(),
                req.cliente(), req.asumeLogistics(), req.solicitante().trim(), fecha, cadena, copia,
                exportacion, sede, tipoAnticipo);
    }

    // ---------------------------------------------------------------------------------
    // Enriquecimiento posterior al alta
    // ---------------------------------------------------------------------------------

    private static long ms(long desdeNanos) {
        return (System.nanoTime() - desdeNanos) / 1_000_000;
    }

    private String calcularCodigo(DatosValidados datos, long spId) {
        try {
            return codigos.generar(datos.areaGeneralClave(), datos.concepto(), datos.areaEtiqueta(), spId);
        } catch (Exception e) {
            log.error("No se pudo generar el código para el anticipo {}: {}", spId, e.getMessage());
            return null;
        }
    }

    private void aplicarActualizaciones(long spId, String codigo, DatosValidados datos) {
        Map<String, Object> cambios = new LinkedHashMap<>();
        if (codigo != null) {
            cambios.put("C_x00f3_digoAnticipo", codigo);
        }
        if (!datos.cadena().lookupIds().isEmpty()) {
            cambios.put("AprobadoresLookupId@odata.type", "Collection(Edm.Int32)");
            cambios.put("AprobadoresLookupId", datos.cadena().lookupIds());
        }
        datos.cadena().asignadoA().ifPresent(id -> cambios.put("Asignado_aLookupId", id));

        if (cambios.isEmpty()) {
            return;
        }
        try {
            listClient.actualizarAnticipo(spId, cambios);
        } catch (Exception e) {
            log.error("El anticipo {} se creó pero no se pudo completar (código/aprobadores): {}",
                    spId, e.getMessage());
            audit.error(null, "SOLICITUD_ACTUALIZACION_PARCIAL", "anticipo/" + spId,
                    Map.of("motivo", e.getMessage()));
        }
    }

    // Sin @Transactional a proposito: se invoca desde dentro de la propia clase, donde el
    // proxy de Spring no interviene y la anotacion no tendria efecto. El save del repositorio
    // ya abre su propia transaccion, que es exactamente el alcance que queremos.
    private Anticipo guardarEspejo(long spId, String codigo, String integral, DatosValidados datos,
                                   AuthenticatedUser usuario) {
        Anticipo a = new Anticipo();
        a.setSpId(spId);
        a.setTitulo(datos.razonSocial());
        a.setRazonSocial(datos.razonSocial());
        a.setRucBeneficiario(datos.ruc());
        a.setEmailUsuario(usuario.email());
        a.setEmailAgencia(usuario.email());
        a.setFecha(datos.fecha());
        a.setSolicitante(datos.solicitante());
        a.setConcepto(datos.concepto());
        a.setMoneda(datos.moneda());
        a.setImporte(datos.importe());
        a.setCuentaCorriente(datos.cuenta());
        a.setTipoOperacion(datos.tipoOperacion());
        a.setSede(datos.sede());
        a.setTipoAnticipo(datos.tipoAnticipo());
        a.setReferenciaBl(datos.referenciaBl());
        a.setReferenciaBk(datos.referenciaBk());
        a.setCliente(datos.cliente());
        a.setAsumeLogistics(datos.asumeLogistics());
        a.setAreaGeneral(datos.campos().get("Area_general").toString());
        a.setArea(datos.areaEtiqueta());
        a.setEstado(ESTADO_INICIAL);
        a.setStatusAprob(STATUS_APROBACION_INICIAL);
        a.setDecisionTomada(0);
        a.setCodigoAnticipo(codigo);
        a.setIntegral(integral);
        a.setSpCreated(datos.fecha());
        a.setSpModified(datos.fecha());
        return anticipos.save(a);
    }

    private static Object vacioComoNoAplica(String valor) {
        return (valor == null || valor.isBlank()) ? SIN_DATO : valor.trim();
    }
}
