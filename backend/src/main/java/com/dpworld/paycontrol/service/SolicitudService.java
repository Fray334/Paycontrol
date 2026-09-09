package com.dpworld.paycontrol.service;

import com.dpworld.paycontrol.config.PaycontrolProperties;
import com.dpworld.paycontrol.domain.Anticipo;
import com.dpworld.paycontrol.graph.ExcelIntegralClient;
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
    private final ExcelIntegralClient integrales;
    private final CorreoService correos;
    private final BloqueoService bloqueos;
    private final AnticipoRepository anticipos;
    private final AuditService audit;
    private final PaycontrolProperties props;

    public SolicitudService(CatalogoRepository catalogos,
                            SharePointListClient listClient,
                            CodigoAnticipoService codigos,
                            AprobadoresService aprobadores,
                            ExcelIntegralClient integrales,
                            CorreoService correos,
                            BloqueoService bloqueos,
                            AnticipoRepository anticipos,
                            AuditService audit,
                            PaycontrolProperties props) {
        this.catalogos = catalogos;
        this.listClient = listClient;
        this.codigos = codigos;
        this.aprobadores = aprobadores;
        this.integrales = integrales;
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

        // 1. Nadie con pendientes de rendicion propios puede seguir solicitando. Los del
        //    ejecutivo elegido no cuentan aqui: bloquean a quien puede rendirlos, no a un tercero.
        bloqueos.exigirPuedeSolicitar(usuario.email());

        // 2. Validacion contra catalogos y derivacion de campos automaticos.
        DatosValidados datos = validarYDerivar(req, usuario);

        // 3. Alta en SharePoint: es quien asigna el ID que gobierna todo lo demas.
        long spId = listClient.crearAnticipo(datos.campos());

        // 4. Enriquecimiento posterior. Ninguno de estos pasos debe invalidar el alta.
        String codigo = calcularCodigo(datos, spId);
        String integral = resolverIntegral(datos);
        aplicarActualizaciones(spId, codigo, integral, datos);

        // 5. Espejo local y notificacion.
        Anticipo espejo = guardarEspejo(spId, codigo, integral, datos, usuario);
        correos.confirmacionSolicitud(espejo, datos.copiaCorreo());

        audit.ok(usuario.email(), "SOLICITUD_CREADA", "anticipo/" + spId, Map.of(
                "codigo", codigo == null ? "" : codigo,
                "importe", datos.importe(),
                "moneda", datos.moneda(),
                "area", datos.areaEtiqueta() == null ? "" : datos.areaEtiqueta()));

        return new Resultado(spId, codigo, integral, datos.fecha(), datos.cadena().correos());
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
                                  boolean exportacion) {
    }

    private DatosValidados validarYDerivar(SolicitudAnticipoRequest req, AuthenticatedUser usuario) {

        CatalogoRepository.AreaGeneral areaGeneral = catalogos.areaGeneral(req.areaGeneral())
                .orElseThrow(() -> new ReglaNegocioException("areaGeneral", "El área general no existe"));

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

        boolean exportacion = "Exportación".equalsIgnoreCase(tipoOperacion);
        if (exportacion && (req.referenciaBk() == null || req.referenciaBk().isBlank())) {
            throw new ReglaNegocioException("referenciaBk",
                    "El BK es obligatorio cuando la operación es de exportación");
        }

        // La fecha es del servidor, en UTC. El cliente no puede antedatar una solicitud.
        Instant fecha = Instant.now();

        AprobadoresService.Cadena cadena =
                aprobadores.resolver(req.solicitante(), claveAprobacion, req.importe());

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

        List<String> copia = cadena.ejecutivoEmail().map(List::of).orElse(List.of());

        return new DatosValidados(campos, areaGeneral.clave(), areaEtiqueta, claveAprobacion,
                conceptoEfectivo, beneficiario.titulo(), beneficiario.ruc(), cuenta, req.moneda(),
                req.importe(), tipoOperacion, req.referenciaBl().trim(), req.referenciaBk(),
                req.cliente(), req.asumeLogistics(), req.solicitante().trim(), fecha, cadena, copia,
                exportacion);
    }

    // ---------------------------------------------------------------------------------
    // Enriquecimiento posterior al alta
    // ---------------------------------------------------------------------------------

    private String calcularCodigo(DatosValidados datos, long spId) {
        try {
            return codigos.generar(datos.areaGeneralClave(), datos.concepto(), datos.areaEtiqueta(), spId);
        } catch (Exception e) {
            log.error("No se pudo generar el código para el anticipo {}: {}", spId, e.getMessage());
            return null;
        }
    }

    private String resolverIntegral(DatosValidados datos) {
        try {
            // Exportacion busca por BK; el resto por BL. Identico al flujo original.
            String referencia = datos.exportacion() ? datos.referenciaBk() : datos.referenciaBl();
            return integrales.buscar(referencia, datos.exportacion()).orElse(null);
        } catch (Exception e) {
            log.warn("No se pudo resolver el Integral: {}", e.getMessage());
            return null;
        }
    }

    private void aplicarActualizaciones(long spId, String codigo, String integral, DatosValidados datos) {
        Map<String, Object> cambios = new LinkedHashMap<>();
        if (codigo != null) {
            cambios.put("C_x00f3_digoAnticipo", codigo);
        }
        if (integral != null) {
            cambios.put("Integral", integral);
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
            log.error("El anticipo {} se creó pero no se pudo completar (código/integral/aprobadores): {}",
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
