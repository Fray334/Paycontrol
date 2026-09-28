package com.dpworld.paycontrol.service;

import com.dpworld.paycontrol.config.PaycontrolProperties;
import com.dpworld.paycontrol.domain.Anticipo;
import com.dpworld.paycontrol.domain.EnvioFactura;
import com.dpworld.paycontrol.domain.FacturaExtraida;
import com.dpworld.paycontrol.graph.SharePointListClient;
import com.dpworld.paycontrol.graph.SharePointRestClient;
import com.dpworld.paycontrol.repo.AnticipoRepository;
import com.dpworld.paycontrol.repo.EnvioFacturaRepository;
import com.dpworld.paycontrol.repo.FacturaExtraidaRepository;
import com.dpworld.paycontrol.repo.FacturaStagingRepository;
import com.dpworld.paycontrol.security.AuditService;
import com.dpworld.paycontrol.security.AuthenticatedUser;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

/**
 * Rendicion de facturas contra un anticipo ya pagado.
 *
 * <p>Es el equivalente del flujo 'Ejecutivo_enviar_facturas', con la diferencia sustancial
 * que motivo este rediseno: aquel flujo recibia el importe del anticipo y el BL como
 * parametros y no los usaba en ninguna accion. Sumaba los totales leidos y los escribia como
 * texto en Observaciones, sin comparar nada. Aqui la conciliacion existe de verdad y puede
 * detener el envio.
 *
 * <p>El proceso tiene dos fases deliberadamente separadas:
 * <ol>
 *   <li><b>Analisis</b>: se validan y guardan los archivos en espera, se leen con el modelo
 *       y se concilian montos y referencias. Nada se adjunta todavia.</li>
 *   <li><b>Confirmacion</b>: solo entonces se adjuntan a SharePoint y se actualiza el
 *       registro. Si la conciliacion cuadro, esta fase se encadena de forma automatica.</li>
 * </ol>
 * La separacion importa porque un adjunto en una lista de SharePoint no se puede retirar sin
 * dejar rastro: conviene estar seguro antes de escribir.
 */
@Service
public class FacturaService {

    private static final Logger log = LoggerFactory.getLogger(FacturaService.class);

    private static final String ESTADO_ENVIADO_COSTOS = "Enviado a costos";
    private static final String ESTADO_RENDIDO = "Rendido a contabilidad";
    private static final String AREA_FFWW = "FFWW";
    private static final int MAX_LONGITUD_NFACTURA = 255;

    /** Tope del multiplo admitido: por encima, cualquier total acabaria cuadrando con algo. */
    private static final int MAX_VECES_IMPORTE = 50;

    private final AnticipoRepository anticipos;
    private final EnvioFacturaRepository envios;
    private final FacturaExtraidaRepository extraidas;
    private final FacturaStagingRepository staging;
    private final GeminiFacturaClient gemini;
    private final ExpansorDeFacturas expansor;
    private final SituacionService situaciones;
    private final SharePointRestClient sharePointRest;
    private final SharePointListClient listClient;
    private final BloqueoService bloqueos;
    private final AuditService audit;
    private final PaycontrolProperties props;
    private final IdentidadService identidad;
    private final ExpedienteService expedientes;
    private final DocumentoService documentos;
    private final CorreoService correos;
    private final ParticionService particiones;

    public FacturaService(AnticipoRepository anticipos,
                          EnvioFacturaRepository envios,
                          FacturaExtraidaRepository extraidas,
                          FacturaStagingRepository staging,
                          GeminiFacturaClient gemini,
                          ExpansorDeFacturas expansor,
                          SituacionService situaciones,
                          SharePointRestClient sharePointRest,
                          SharePointListClient listClient,
                          BloqueoService bloqueos,
                          AuditService audit,
                          PaycontrolProperties props,
                          IdentidadService identidad,
                          ExpedienteService expedientes,
                          DocumentoService documentos,
                          CorreoService correos,
                          ParticionService particiones) {
        this.correos = correos;
        this.particiones = particiones;
        this.identidad = identidad;
        this.expedientes = expedientes;
        this.documentos = documentos;
        this.anticipos = anticipos;
        this.envios = envios;
        this.extraidas = extraidas;
        this.staging = staging;
        this.gemini = gemini;
        this.expansor = expansor;
        this.situaciones = situaciones;
        this.sharePointRest = sharePointRest;
        this.listClient = listClient;
        this.bloqueos = bloqueos;
        this.audit = audit;
        this.props = props;
    }

    // ---------------------------------------------------------------------------------
    // Resultados
    // ---------------------------------------------------------------------------------

    public record Discrepancia(String tipo, String mensaje) {
    }

    /** Una factura leida, tal como se muestra antes de rendir. */
    public record FacturaDetalle(String archivo, String contenedor, String numero, BigDecimal total,
                                 String referencia, boolean referenciaCoincide) {
    }

    /**
     * @param veces               cuantas veces cabe el importe del anticipo en el total facturado
     *                            (1 = coincide exacto, 2 o mas = multiplo, 0 = no cuadra)
     * @param referenciasAnticipo documentos que el anticipo declara en REFERENCIA y REFERENCIA-BK
     * @param avisos              incidencias no bloqueantes (por ejemplo, lo omitido de un comprimido)
     */
    public record Analisis(long envioId, String estado, int archivos,
                           BigDecimal importeAnticipo, BigDecimal totalFacturado, BigDecimal diferencia,
                           boolean montoCoincide, boolean blCoincide, int veces,
                           List<String> numerosFactura, List<String> referencias,
                           List<String> referenciasAnticipo, List<FacturaDetalle> facturas,
                           List<String> avisos,
                           List<Discrepancia> discrepancias, String mensaje, boolean requiereConfirmacion) {
    }

    // ---------------------------------------------------------------------------------
    // Fase 1: analisis
    // ---------------------------------------------------------------------------------

    @Transactional
    public Analisis analizar(long anticipoId, List<MultipartFile> archivos, String comentario,
                             AuthenticatedUser usuario) {

        Anticipo anticipo = cargarPropio(anticipoId, usuario);
        validarArchivos(archivos);

        // Lo que sube el usuario puede ser PDF, comprimidos, o ambos: aqui queda todo en PDF.
        ExpansorDeFacturas.Expansion expansion = expansor.expandir(archivos,
                props.gemini().maxBytesPorArchivo(), props.gemini().maxDocumentosPorEnvio());
        List<ExpansorDeFacturas.Documento> documentos = expansion.documentos();
        List<String> avisos = new ArrayList<>(expansion.avisos());

        EnvioFactura envio = new EnvioFactura();
        envio.setAnticipoSpId(anticipoId);
        envio.setEmailUsuario(usuario.email());
        envio.setArchivos(documentos.size());
        envio.setImporteAnticipo(anticipo.getImporte());
        envio.setComentario(comentarioValido(comentario));
        envio = envios.save(envio);

        java.util.Set<String> documentosAnticipo = documentosDe(anticipo);

        // Los archivos se guardan en espera antes de leer: si la lectura falla o el modelo esta
        // saturado, el envio sigue siendo confirmable sin volver a subir nada.
        List<GeminiFacturaClient.Documento> aLeer = new ArrayList<>();
        Map<String, ExpansorDeFacturas.Documento> porNombre = new java.util.LinkedHashMap<>();
        for (ExpansorDeFacturas.Documento documento : documentos) {
            String nombre = SharePointRestClient.sanearNombre(documento.nombre());
            staging.guardar(envio.getId(), nombre, documento.contentType(), documento.contenido());
            aLeer.add(new GeminiFacturaClient.Documento(nombre, documento.contenido(), documento.contentType()));
            porNombre.put(nombre, documento);
        }

        Conciliacion c = conciliar(aLeer, porNombre, anticipo.getImporte(), anticipo.getMoneda(),
                documentosAnticipo, "Envio " + envio.getId());
        for (Leida l : c.leidas()) {
            FacturaExtraida registro = new FacturaExtraida();
            registro.setAnticipoSpId(anticipoId);
            registro.setEnvioId(envio.getId());
            registro.setArchivoNombre(l.archivo());
            registro.setNumeroFactura(l.factura().numeroFactura());
            registro.setTotal(l.factura().total());
            registro.setShippingReference(l.factura().shippingReference());
            extraidas.save(registro);
        }
        BigDecimal total = c.total();
        BigDecimal importe = c.importe();
        BigDecimal diferencia = c.diferencia();
        int veces = c.veces();
        boolean montoCoincide = c.montoCoincide();
        boolean blCoincide = c.blCoincide();
        LinkedHashSet<String> numeros = c.numeros();
        LinkedHashSet<String> referencias = c.referencias();
        List<FacturaDetalle> detalles = c.detalles();
        List<Discrepancia> discrepancias = c.discrepancias();

        envio.setTotalExtraido(total);
        envio.setDiferencia(diferencia);
        envio.setMontoCoincide(montoCoincide);
        envio.setBlCoincide(blCoincide);
        envio.setNumerosFactura(String.join("/", numeros));
        envio.setReferenciasExtraidas(String.join(" - ", referencias));

        boolean requiereConfirmacion = !discrepancias.isEmpty();
        envio.setRequirioConfirmacion(requiereConfirmacion);
        envio.setEstado(requiereConfirmacion ? EnvioFactura.CONFIRMACION_REQUERIDA : EnvioFactura.PENDIENTE);
        envio = envios.save(envio);

        audit.ok(usuario.email(), "FACTURA_ANALIZADA", "anticipo/" + anticipoId, Map.of(
                "envio", envio.getId(),
                "archivos", archivos.size(),
                "total", total,
                "montoCoincide", montoCoincide,
                "blCoincide", blCoincide));

        if (!requiereConfirmacion) {
            // Todo cuadra: se completa sin molestar al usuario.
            return completar(envio.getId(), usuario, false);
        }

        return new Analisis(envio.getId(), envio.getEstado(), documentos.size(), importe, total, diferencia,
                montoCoincide, blCoincide, veces, new ArrayList<>(numeros), new ArrayList<>(referencias),
                new ArrayList<>(documentosAnticipo), detalles, avisos,
                discrepancias,
                "Se detectaron diferencias. Revise el detalle y confirme si desea rendir de todos modos.",
                true);
    }

    // ---------------------------------------------------------------------------------
    // Fase 2: confirmacion y envio
    // ---------------------------------------------------------------------------------

    @Transactional
    public Analisis confirmar(long envioId, AuthenticatedUser usuario) {
        EnvioFactura envio = envios.findByIdAndEmailUsuarioIgnoreCase(envioId, usuario.email())
                .orElseThrow(() -> new ReglaNegocioException("El envío no existe o no le pertenece"));

        if (EnvioFactura.COMPLETADO.equals(envio.getEstado())) {
            throw new ReglaNegocioException("Este envío ya fue procesado");
        }
        if (EnvioFactura.CANCELADO.equals(envio.getEstado())) {
            throw new ReglaNegocioException("Este envío fue cancelado");
        }

        envio.setConfirmadoPorUsuario(true);
        envios.save(envio);
        return completar(envioId, usuario, true);
    }

    /**
     * Rinde en parte (fase 6): lo facturado queda en el anticipo y el resto pasa a un saldo nuevo.
     * Solo cuando lo facturado es menor que el importe y no es un multiplo suyo; en otro caso no
     * hay saldo que separar.
     */
    @Transactional
    public Analisis confirmarParcial(long envioId, AuthenticatedUser usuario) {
        EnvioFactura envio = envios.findByIdAndEmailUsuarioIgnoreCase(envioId, usuario.email())
                .orElseThrow(() -> new ReglaNegocioException("El envío no existe o no le pertenece"));
        if (EnvioFactura.COMPLETADO.equals(envio.getEstado()) || EnvioFactura.CANCELADO.equals(envio.getEstado())) {
            throw new ReglaNegocioException("Este envío ya no se puede confirmar");
        }
        Anticipo anticipo = cargarPropio(envio.getAnticipoSpId(), usuario);
        BigDecimal total = envio.getTotalExtraido();
        BigDecimal importe = anticipo.getImporte();
        if (total == null || total.signum() <= 0 || importe == null || total.compareTo(importe) >= 0
                || vecesElImporte(total, importe) > 0) {
            throw new ReglaNegocioException(
                    "Solo se rinde en parte cuando lo facturado es menor que el importe del anticipo");
        }

        ParticionService.Resultado p = particiones.partir(anticipo, total, usuario);

        // El anticipo ya vale lo facturado: el importe cuadra. Si el BL no coincidia, sigue constando.
        envio.setImporteAnticipo(total);
        envio.setMontoCoincide(true);
        envio.setDiferencia(BigDecimal.ZERO.setScale(2));
        envio.setRequirioConfirmacion(!Boolean.TRUE.equals(envio.getBlCoincide()));
        envio.setConfirmadoPorUsuario(true);
        envios.save(envio);

        Analisis a = completar(envioId, usuario, true);
        String simbolo = anticipo.getMoneda() == null ? "" : anticipo.getMoneda() + " ";
        return new Analisis(a.envioId(), a.estado(), a.archivos(), a.importeAnticipo(), a.totalFacturado(),
                a.diferencia(), a.montoCoincide(), a.blCoincide(), a.veces(), a.numerosFactura(), a.referencias(),
                a.referenciasAnticipo(), a.facturas(), a.avisos(), a.discrepancias(),
                "Rendido en parte: " + p.codigoOriginal() + " queda por " + simbolo + total.toPlainString()
                        + " y el saldo de " + simbolo + p.saldo().toPlainString() + " pasa a " + p.codigoSaldo()
                        + ", pendiente de factura. " + a.mensaje(),
                false);
    }

    @Transactional
    public void cancelar(long envioId, AuthenticatedUser usuario) {
        EnvioFactura envio = envios.findByIdAndEmailUsuarioIgnoreCase(envioId, usuario.email())
                .orElseThrow(() -> new ReglaNegocioException("El envío no existe o no le pertenece"));
        if (EnvioFactura.COMPLETADO.equals(envio.getEstado())) {
            throw new ReglaNegocioException("Este envío ya fue procesado y no puede cancelarse");
        }
        envio.setEstado(EnvioFactura.CANCELADO);
        envios.save(envio);
        staging.eliminarPorEnvio(envioId);
        audit.ok(usuario.email(), "FACTURA_CANCELADA", "envio/" + envioId, Map.of());
    }

    private Analisis completar(long envioId, AuthenticatedUser usuario, boolean confirmado) {
        EnvioFactura envio = envios.findById(envioId)
                .orElseThrow(() -> new ReglaNegocioException("El envío no existe"));
        Anticipo anticipo = anticipos.findById(envio.getAnticipoSpId())
                .orElseThrow(() -> new ReglaNegocioException("El anticipo no existe"));

        List<FacturaStagingRepository.ArchivoEnEspera> archivos = staging.porEnvio(envioId);
        if (archivos.isEmpty()) {
            envio.setEstado(EnvioFactura.FALLIDO);
            envio.setError("Los archivos caducaron antes de confirmarse");
            envios.save(envio);
            throw new ReglaNegocioException(
                    "Los archivos ya no están disponibles. Vuelva a cargarlos.");
        }

        // Rendir no confirma el pago: hay anticipos que se pagan despues de enviar la factura. Si no
        // estaba confirmado, sigue sin estarlo hasta que alguien lo diga (SituacionService).

        try {
            // 1. Adjuntar en SharePoint.
            for (FacturaStagingRepository.ArchivoEnEspera archivo : archivos) {
                sharePointRest.adjuntar(anticipo.getSpId(), archivo.nombre(), archivo.contenido());
            }

            // 2. Actualizar el registro. N Factura acumula lo previo, como hacia el flujo.
            String nFactura = acumularNumerosFactura(anticipo.getNFactura(), envio.getNumerosFactura());
            String estado = AREA_FFWW.equalsIgnoreCase(anticipo.getAreaGeneral())
                    ? ESTADO_RENDIDO
                    : ESTADO_ENVIADO_COSTOS;
            String observaciones = construirObservaciones(envio, anticipo, confirmado);

            listClient.actualizarAnticipo(anticipo.getSpId(), Map.of(
                    "factura_subida", true,
                    "NFactura", nFactura,
                    "Estado", estado,
                    "Observaciones", observaciones));

            // 3. Reflejar en el espejo local.
            anticipo.setFacturaSubida(true);
            anticipo.setNFactura(nFactura);
            anticipo.setEstado(estado);
            anticipo.setObservaciones(observaciones);
            anticipos.save(anticipo);

            // 4. Cerrar el envio y liberar el espacio de espera.
            envio.setEstado(EnvioFactura.COMPLETADO);
            envio.setCompletadoEn(Instant.now());
            envios.save(envio);
            staging.eliminarPorEnvio(envioId);

            // 5. Replicar de inmediato los adjuntos recien subidos.
            //
            //    Sin esto la factura no aparece hasta el siguiente repaso, que se salta si el
            //    anticipo se miro hace menos de diez minutos: justo lo que ocurre siempre,
            //    porque para rendir hay que abrir antes el detalle. El resultado era una
            //    rendicion correcta cuyo documento no se veia por ninguna parte.
            try {
                documentos.repasarCatalogo(anticipo.getSpId());
            } catch (Exception e) {
                log.warn("No se pudo replicar el adjunto del anticipo {}: {}",
                        anticipo.getSpId(), e.getMessage());
            }

            // 6. Abrir el expediente: a partir de aqui el anticipo circula por las bandejas.
            //    Tambien cubre la subsanacion, que es rendir de nuevo algo ya observado.
            expedientes.alRendirFactura(anticipo.getSpId(), usuario, envio.getComentario());

            // 6b. Si era el original de una particion, la particion queda completa.
            particiones.marcarRendido(anticipo.getSpId());

            // 7. Si el usuario ya no tiene pendientes, se levanta el bloqueo.
            bloqueos.levantarBloqueosAutomaticos(usuario.email());

            audit.ok(usuario.email(), "FACTURA_ENVIADA", "anticipo/" + anticipo.getSpId(), Map.of(
                    "envio", envioId,
                    "archivos", archivos.size(),
                    "estado", estado,
                    "confirmadoConDiferencias", confirmado && envio.isRequirioConfirmacion()));

            // 8. FFWD: las facturas van por correo a Contabilidad, que no las recibe por bandeja.
            String avisoFfwd = ESTADO_RENDIDO.equals(estado)
                    ? avisarContabilidadFfwd(anticipo, archivos, envio, confirmado, usuario) : "";

            return new Analisis(envioId, EnvioFactura.COMPLETADO, archivos.size(),
                    envio.getImporteAnticipo(), envio.getTotalExtraido(), envio.getDiferencia(),
                    Boolean.TRUE.equals(envio.getMontoCoincide()),
                    Boolean.TRUE.equals(envio.getBlCoincide()),
                    Boolean.TRUE.equals(envio.getMontoCoincide()) ? 1 : 0,
                    partir(envio.getNumerosFactura(), "/"),
                    partir(envio.getReferenciasExtraidas(), " - "),
                    List.of(), detallesDe(envioId), List.of(),
                    List.of(),
                    "Las facturas se enviaron correctamente. El anticipo quedó como '" + estado + "'."
                            + avisoFfwd,
                    false);

        } catch (Exception e) {
            envio.setEstado(EnvioFactura.FALLIDO);
            envio.setError(recortar(e.getMessage(), 500));
            envios.save(envio);
            log.error("Fallo el envio de facturas del anticipo {}: {}", anticipo.getSpId(), e.getMessage());
            throw e;
        }
    }

    /**
     * Correo de la rendicion de FFWD. Si falla, la rendicion sigue hecha —SharePoint ya esta
     * escrito—: el fallo queda en la auditoria y se le dice a quien rinde, para que avise a mano.
     *
     * @return la frase que se anade al mensaje de exito
     */
    private String avisarContabilidadFfwd(Anticipo anticipo, List<FacturaStagingRepository.ArchivoEnEspera> archivos,
                                          EnvioFactura envio, boolean confirmado, AuthenticatedUser usuario) {
        try {
            CorreoService.EnvioRendicion r = correos.rendicionFfwd(anticipo,
                    archivos.stream().map(f -> new CorreoService.ArchivoRendido(f.nombre(), f.contentType(),
                            f.contenido())).toList(),
                    new CorreoService.DatosRendicion(envio.getNumerosFactura(), envio.getTotalExtraido(),
                            envio.getDiferencia(), confirmado && envio.isRequirioConfirmacion(),
                            envio.getComentario(), usuario.email()));
            audit.ok(usuario.email(), "RENDICION_FFWD_CORREO", "anticipo/" + anticipo.getSpId(), Map.of(
                    "para", String.join(",", r.para()),
                    "prueba", r.prueba(),
                    "adjuntos", r.adjuntados(),
                    "sinAdjuntar", r.sinAdjuntar().size()));
            return r.prueba()
                    ? " El correo a Contabilidad salió en modo prueba, solo a " + String.join(", ", r.para()) + "."
                    : " Se envió el correo con las facturas a Contabilidad."
                      + (r.sinAdjuntar().isEmpty() ? ""
                         : " " + r.sinAdjuntar().size() + " archivo(s) no cupieron y se nombran en el correo.");
        } catch (Exception e) {
            log.error("No se pudo enviar el correo de rendicion FFWD del anticipo {}: {}",
                    anticipo.getSpId(), e.getMessage());
            audit.error(usuario.email(), "RENDICION_FFWD_CORREO", "anticipo/" + anticipo.getSpId(),
                    Map.of("error", recortar(String.valueOf(e.getMessage()), 300)));
            return " No se pudo enviar el correo a Contabilidad: avíseles de esta rendición.";
        }
    }

    // ---------------------------------------------------------------------------------
    // Lectura y conciliacion (compartida por rendir y por registrar un anticipo directo)
    // ---------------------------------------------------------------------------------

    private record Leida(String archivo, GeminiFacturaClient.FacturaLeida factura) {
    }

    private record Conciliacion(List<Leida> leidas, List<FacturaDetalle> detalles, BigDecimal total,
                                BigDecimal importe, BigDecimal diferencia, int veces, boolean montoCoincide,
                                boolean blCoincide, LinkedHashSet<String> numeros,
                                LinkedHashSet<String> referencias, List<Discrepancia> discrepancias) {
    }

    /**
     * Lee las facturas y las compara con el importe y los documentos del anticipo. Una sola regla
     * para rendir y para registrar un anticipo directo: si divergieran, la misma factura cuadraria
     * al pedir el anticipo y no al rendirlo.
     */
    private Conciliacion conciliar(List<GeminiFacturaClient.Documento> aLeer,
                                   Map<String, ExpansorDeFacturas.Documento> porNombre,
                                   BigDecimal importeAnticipo, String moneda,
                                   java.util.Set<String> documentosAnticipo, String contexto) {
        BigDecimal total = BigDecimal.ZERO;
        LinkedHashSet<String> numeros = new LinkedHashSet<>();
        LinkedHashSet<String> referencias = new LinkedHashSet<>();
        boolean huboLecturaFallida = false;
        String motivoLectura = null;
        List<FacturaDetalle> detalles = new ArrayList<>();
        List<Leida> leidas = new ArrayList<>();

        // Una sola llamada para todo el envio siempre que quepa: ver GeminiFacturaClient.
        GeminiFacturaClient.Lectura lectura = gemini.leer(aLeer);
        log.info("{}: {} documentos leidos en {} llamadas ({} de memoria, {} tokens)",
                contexto, aLeer.size(), lectura.llamadas(), lectura.documentosDesdeCache(),
                lectura.tokensEntrada() + lectura.tokensSalida());

        for (GeminiFacturaClient.LecturaDocumento leido : lectura.documentos()) {
            String nombre = leido.nombre();
            ExpansorDeFacturas.Documento documento = porNombre.get(nombre);

            if (!leido.exito() || leido.facturas().isEmpty()) {
                huboLecturaFallida = true;
                // Se guarda el motivo del primero que falla. Sin el, un envio con la lectura
                // automatica apagada produce las mismas tres discrepancias que un PDF ilegible,
                // y quien rinde no puede distinguir un problema suyo de una funcion desactivada.
                if (motivoLectura == null && leido.error() != null) {
                    motivoLectura = leido.error();
                }
            }

            for (GeminiFacturaClient.FacturaLeida f : leido.facturas()) {
                leidas.add(new Leida(nombre, f));
                if (f.total() != null) {
                    total = total.add(f.total());
                }
                if (f.numeroFactura() != null) {
                    numeros.add(f.numeroFactura());
                }
                if (f.shippingReference() != null) {
                    referencias.add(f.shippingReference());
                }
                detalles.add(new FacturaDetalle(nombre,
                        documento == null ? null : documento.contenedor(),
                        f.numeroFactura(), f.total(), f.shippingReference(),
                        coincideConAlguno(f.shippingReference(), documentosAnticipo)));
            }
        }

        total = total.setScale(2, RoundingMode.HALF_UP);

        BigDecimal importe = importeAnticipo == null ? BigDecimal.ZERO : importeAnticipo;
        BigDecimal diferencia = total.subtract(importe).setScale(2, RoundingMode.HALF_UP);
        int veces = vecesElImporte(total, importe);
        boolean montoCoincide = veces >= 1;
        boolean blCoincide = detalles.stream().anyMatch(FacturaDetalle::referenciaCoincide);

        List<Discrepancia> discrepancias = new ArrayList<>();
        if (huboLecturaFallida) {
            discrepancias.add(new Discrepancia("LECTURA",
                    "No se pudieron leer automáticamente todos los documentos"
                    + (motivoLectura == null ? "" : " (" + motivoLectura + ")")
                    + ". Verifique los datos antes de continuar."));
        }
        if (total.signum() == 0) {
            discrepancias.add(new Discrepancia("SIN_MONTO",
                    "No se detectó ningún monto en los documentos adjuntos."));
        } else if (!montoCoincide) {
            discrepancias.add(new Discrepancia("MONTO", String.format(Locale.ROOT,
                    "El total facturado (%s %s) no coincide con el importe del anticipo (%s %s) "
                    + "ni es un múltiplo suyo. Diferencia: %s %s.",
                    moneda, total.toPlainString(), moneda, importe.toPlainString(),
                    moneda, diferencia.toPlainString())));
        }
        if (!blCoincide) {
            discrepancias.add(new Discrepancia("BL", referencias.isEmpty()
                    ? "No se detectó ningún documento (BL/BK/HBL) en las facturas."
                    : "Los documentos de las facturas (" + String.join(", ", referencias)
                      + ") no figuran entre los del anticipo ("
                      + (documentosAnticipo.isEmpty() ? "el anticipo no declara ninguno"
                                                      : String.join(", ", documentosAnticipo)) + ")."));
        }
        return new Conciliacion(leidas, detalles, total, importe, diferencia, veces, montoCoincide, blCoincide,
                numeros, referencias, discrepancias);
    }

    // ---------------------------------------------------------------------------------
    // Anticipo directo: la factura se lee antes de que exista el anticipo
    // ---------------------------------------------------------------------------------

    /** Un documento listo para adjuntar: ya expandido del ZIP y con nombre saneado. */
    public record DocumentoListo(String nombre, String contentType, byte[] contenido) {
    }

    /** Lo leido al registrar un anticipo directo. No se guarda nada: el anticipo aun no existe. */
    public record LecturaPrevia(Analisis analisis, List<DocumentoListo> documentos, String observaciones,
                                String numerosFactura) {
    }

    /**
     * Lee las facturas de un anticipo directo contra los datos del formulario, antes de crearlo.
     * Mismas comprobaciones de archivos y misma conciliacion que al rendir. Si el usuario vuelve a
     * enviar el formulario para confirmar las diferencias, la memoria de Gemini (por SHA-256) evita
     * leer dos veces lo mismo.
     */
    public LecturaPrevia leerAntesDeRegistrar(List<MultipartFile> archivos, BigDecimal importe, String moneda,
                                              String referenciaBl, String referenciaBk, boolean confirmado,
                                              String comentario) {
        validarArchivos(archivos);
        String comentarioLimpio = comentarioValido(comentario);
        ExpansorDeFacturas.Expansion expansion = expansor.expandir(archivos,
                props.gemini().maxBytesPorArchivo(), props.gemini().maxDocumentosPorEnvio());
        List<DocumentoListo> listos = new ArrayList<>();
        List<GeminiFacturaClient.Documento> aLeer = new ArrayList<>();
        Map<String, ExpansorDeFacturas.Documento> porNombre = new java.util.LinkedHashMap<>();
        for (ExpansorDeFacturas.Documento d : expansion.documentos()) {
            String nombre = SharePointRestClient.sanearNombre(d.nombre());
            listos.add(new DocumentoListo(nombre, d.contentType(), d.contenido()));
            aLeer.add(new GeminiFacturaClient.Documento(nombre, d.contenido(), d.contentType()));
            porNombre.put(nombre, d);
        }
        java.util.Set<String> documentosAnticipo = documentosDe(referenciaBl, referenciaBk);
        Conciliacion c = conciliar(aLeer, porNombre, importe, moneda, documentosAnticipo, "Anticipo directo");
        boolean requiere = !c.discrepancias().isEmpty();

        // Mismo formato de una linea que al rendir, para que se lea igual en la lista.
        List<String> partes = new ArrayList<>();
        if (!c.referencias().isEmpty()) {
            partes.add("BL/BK " + String.join(" - ", c.referencias()));
        }
        partes.add("facturado " + c.total().toPlainString());
        if (!c.montoCoincide()) {
            partes.add("dif. " + c.diferencia().toPlainString() + " sobre " + moneda + " " + c.importe().toPlainString());
        }
        if (!c.blCoincide()) {
            partes.add("BL no coincide");
        }
        if (confirmado && requiere) {
            partes.add("confirmado con diferencias");
        }
        String observaciones = String.join(" · ", partes)
                + (comentarioLimpio == null ? "" : "\n" + comentarioLimpio);

        Analisis analisis = new Analisis(0, requiere ? "CONFIRMACION_REQUERIDA" : "PREVIA", listos.size(),
                c.importe(), c.total(), c.diferencia(), c.montoCoincide(), c.blCoincide(), c.veces(),
                new ArrayList<>(c.numeros()), new ArrayList<>(c.referencias()), new ArrayList<>(documentosAnticipo),
                c.detalles(), new ArrayList<>(expansion.avisos()), c.discrepancias(),
                requiere ? "Se detectaron diferencias. Revise el detalle y confirme si desea registrar de todos modos."
                         : "Las facturas cuadran con el anticipo.",
                requiere);
        return new LecturaPrevia(analisis, listos, recortar(observaciones, 2000),
                recortar(String.join("/", c.numeros()), MAX_LONGITUD_NFACTURA));
    }

    // ---------------------------------------------------------------------------------
    // Consultas auxiliares
    // ---------------------------------------------------------------------------------

    public List<FacturaExtraida> facturasDe(long anticipoId, AuthenticatedUser usuario) {
        cargarPropio(anticipoId, usuario);
        return extraidas.findByAnticipoSpIdOrderByCreadoEnDesc(anticipoId);
    }

    // ---------------------------------------------------------------------------------
    // Validaciones y utilidades
    // ---------------------------------------------------------------------------------

    /**
     * El anticipo debe existir y el usuario debe poder rendirlo.
     *
     * <p>Pueden hacerlo quien lo registro, el ejecutivo a cuyo nombre se pidio y los
     * administradores (general o del area). Ver
     * {@link com.dpworld.paycontrol.service.IdentidadService#puedeRendir}.
     */
    private Anticipo cargarPropio(long anticipoId, AuthenticatedUser usuario) {
        Anticipo anticipo = anticipos.findById(anticipoId)
                .orElseThrow(() -> new ReglaNegocioException("El anticipo indicado no existe"));

        boolean permitido = identidad.puedeRendir(
                anticipo.getEmailUsuario(), anticipo.getSolicitante(), anticipo.getArea(),
                usuario.email(), usuario.isAdmin())
                || costosCorrigeDirecto(anticipo, usuario);
        if (!permitido) {
            audit.denegado(usuario.email(), "FACTURA_ACCESO_AJENO", "anticipo/" + anticipoId, Map.of());
            throw new ReglaNegocioException(
                    "No puede rendir este anticipo: no lo registro usted ni se pidio a su nombre");
        }
        if ("Anulado".equalsIgnoreCase(String.valueOf(anticipo.getEstado()))) {
            throw new ReglaNegocioException("El anticipo está anulado");
        }
        // La misma frontera que pinta el historial, aplicada aquí: quien sepa mandar la petición a
        // mano tampoco puede rendir lo que aún no se ha pagado o lo que ya se cerró.
        String situacion = situaciones.situacionDe(anticipoId);
        if (SituacionService.EN_APROBACION.equals(situacion)) {
            throw new ReglaNegocioException("Este anticipo todavía está en aprobación: no hay pago que rendir");
        }
        if (SituacionService.APROBADO.equals(situacion)) {
            throw new ReglaNegocioException(
                    "Este anticipo está aprobado pero contabilidad aún no generó el PDF: no hay pago que rendir");
        }
        if (SituacionService.RECHAZADO.equals(situacion)) {
            throw new ReglaNegocioException("Este anticipo fue rechazado: no hay pago que rendir");
        }
        if (SituacionService.CERRADO.equals(situacion)) {
            throw new ReglaNegocioException("Este anticipo ya está cerrado");
        }
        return anticipo;
    }

    /**
     * Costos puede adjuntar o corregir la factura de un anticipo directo que esta en su bandeja
     * (27/09/2026). A menudo lo piden ellos mismos y lo corrigen despues; sin esto tenian que
     * devolverlo a quien ya eran ellos para poder subir la factura buena. Solo directos y solo
     * mientras el expediente esta en manos de Costos: el resto sigue siendo cosa de quien rinde.
     */
    private boolean costosCorrigeDirecto(Anticipo anticipo, AuthenticatedUser usuario) {
        if (!usuario.tieneRol(com.dpworld.paycontrol.security.AuthenticatedUser.Role.COSTOS)
                || !com.dpworld.paycontrol.web.dto.SolicitudAnticipoRequest.ANTICIPO_DIRECTO.equals(anticipo.getTipoAnticipo())) {
            return false;
        }
        String estado = expedientes.estadoActual(anticipo.getSpId());
        return ExpedienteService.responsableDe(estado) == ExpedienteService.Responsable.COSTOS;
    }

    private void validarArchivos(List<MultipartFile> archivos) {
        PaycontrolProperties.Gemini cfg = props.gemini();

        if (archivos == null || archivos.isEmpty()) {
            throw new ReglaNegocioException("Debe adjuntar al menos una factura");
        }
        if (archivos.size() > cfg.maxArchivosPorEnvio()) {
            throw new ReglaNegocioException(
                    "Puede adjuntar como máximo " + cfg.maxArchivosPorEnvio() + " archivos por envío");
        }
        for (MultipartFile archivo : archivos) {
            if (archivo.isEmpty()) {
                throw new ReglaNegocioException("Uno de los archivos está vacío");
            }
            if (archivo.getSize() > cfg.maxBytesPorArchivo()) {
                throw new ReglaNegocioException("El archivo '" + archivo.getOriginalFilename()
                        + "' supera el tamaño máximo permitido");
            }
            // No basta con la extension ni con el content type declarado: ambos los controla
            // el cliente. Se comprueba la firma real del fichero, que ha de ser PDF o un
            // comprimido con PDF dentro (lo que abre despues el expansor).
            byte[] cabecera = new byte[8];
            try (var in = archivo.getInputStream()) {
                int leidos = in.read(cabecera);
                byte[] firma = java.util.Arrays.copyOf(cabecera, Math.max(leidos, 0));
                if (!ExpansorDeFacturas.esPdf(firma) && !ExpansorDeFacturas.esZip(firma)) {
                    throw new ReglaNegocioException("El archivo '" + archivo.getOriginalFilename()
                            + "' no es un PDF ni un comprimido (.zip) de facturas en PDF");
                }
            } catch (java.io.IOException e) {
                throw new ReglaNegocioException("No se pudo leer el archivo '"
                        + archivo.getOriginalFilename() + "'");
            }
        }
    }

    private static byte[] leer(MultipartFile archivo) {
        try {
            return archivo.getBytes();
        } catch (java.io.IOException e) {
            throw new ReglaNegocioException("No se pudo leer el archivo " + archivo.getOriginalFilename());
        }
    }

    /**
     * Tolerancia combinada: se acepta la diferencia si cae por debajo del margen absoluto o
     * del relativo. El absoluto cubre los redondeos de centimos en importes pequenos; el
     * relativo evita que un anticipo grande pase por alto una diferencia significativa.
     */
    /**
     * Cuantas veces cabe el importe del anticipo en el total facturado.
     *
     * <p>Lo corriente es rendir con varias facturas que suman justo el anticipo, pero tambien es
     * habitual que el mismo anticipo cubra varias operaciones iguales y lo facturado sea un
     * multiplo exacto del importe. Cualquiera de los dos casos cuadra; el resto, no.
     *
     * @return 1 si coincide con el importe, 2 o mas si es ese multiplo, 0 si no cuadra
     */
    private int vecesElImporte(BigDecimal total, BigDecimal importe) {
        if (total == null || importe == null || importe.signum() <= 0 || total.signum() <= 0) {
            return 0;
        }
        int veces = total.divide(importe, 0, RoundingMode.HALF_UP).intValue();
        if (veces < 1 || veces > MAX_VECES_IMPORTE) {
            return 0;
        }
        return dentroDeTolerancia(total, importe.multiply(BigDecimal.valueOf(veces)), veces) ? veces : 0;
    }

    /** La tolerancia absoluta se multiplica por las veces: cada factura redondea a su modo. */
    private boolean dentroDeTolerancia(BigDecimal total, BigDecimal esperado, int veces) {
        if (total == null || esperado == null || esperado.signum() == 0) {
            return false;
        }
        BigDecimal diferencia = total.subtract(esperado).abs();
        if (diferencia.compareTo(props.gemini().toleranciaAbsoluta().multiply(BigDecimal.valueOf(veces))) <= 0) {
            return true;
        }
        BigDecimal relativa = diferencia.divide(esperado.abs(), 6, RoundingMode.HALF_UP);
        return relativa.compareTo(props.gemini().toleranciaRelativa()) <= 0;
    }

    /**
     * Documentos que declara el anticipo, sacados de REFERENCIA y REFERENCIA-BK con el mismo
     * analizador que usa el formulario: ambos campos pueden traer varios documentos juntos,
     * separados de maneras distintas segun quien los escribiera.
     */
    private static java.util.Set<String> documentosDe(Anticipo anticipo) {
        return documentosDe(anticipo.getReferenciaBl(), anticipo.getReferenciaBk());
    }

    private static java.util.Set<String> documentosDe(String referenciaBl, String referenciaBk) {
        LinkedHashSet<String> documentos = new LinkedHashSet<>();
        for (ReferenciasDocumento.Segmento segmento
                : ReferenciasDocumento.analizar(referenciaBl, referenciaBk)) {
            for (ReferenciasDocumento.Documento d : segmento.documentos()) {
                documentos.add(d.referencia());
            }
            if (segmento.documentos().isEmpty() && segmento.respaldo() != null) {
                documentos.add(segmento.respaldo().referencia());
            }
        }
        return documentos;
    }

    /**
     * Si el documento leido en una factura es uno de los del anticipo.
     *
     * <p>Se compara sin signos ni espacios y admitiendo que uno contenga al otro, porque el mismo
     * embarque aparece como MEDUXX123456, MEDU-XX123456 o solo XX123456 segun quien lo escriba.
     * Por debajo de cinco caracteres no se admite la coincidencia parcial: a esa longitud empareja
     * cualquier cosa.
     */
    private static boolean coincideConAlguno(String referencia, java.util.Set<String> documentosAnticipo) {
        String r = normalizar(referencia);
        if (r.isEmpty() || documentosAnticipo.isEmpty()) {
            return false;
        }
        for (String documento : documentosAnticipo) {
            String d = normalizar(documento);
            if (d.isEmpty()) {
                continue;
            }
            if (d.equals(r)) {
                return true;
            }
            int minimo = Math.min(d.length(), r.length());
            if (minimo >= 5 && (d.contains(r) || r.contains(d))) {
                return true;
            }
        }
        return false;
    }

    /** Lo leido en un envio, para mostrarlo tambien cuando ya se completo. */
    private List<FacturaDetalle> detallesDe(long envioId) {
        List<FacturaDetalle> detalles = new ArrayList<>();
        for (FacturaExtraida f : extraidas.findByEnvioId(envioId)) {
            detalles.add(new FacturaDetalle(f.getArchivoNombre(), null, f.getNumeroFactura(), f.getTotal(),
                    f.getShippingReference(), false));
        }
        return detalles;
    }

    /**
     * Compara las referencias leidas con el BL y el BK del anticipo. Se normaliza a
     * alfanumerico en mayusculas porque las facturas escriben el mismo BL con guiones,
     * espacios o barras segun el emisor.
     */
    private static String normalizar(String valor) {
        return valor == null ? "" : valor.toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]", "");
    }

    /**
     * Acumula los numeros de factura. El flujo original truncaba a 255 caracteres sin avisar;
     * aqui se conserva el mismo limite de la columna pero se deja constancia en el log.
     */
    private String acumularNumerosFactura(String previo, String nuevos) {
        String combinado = (previo == null || previo.isBlank())
                ? textoOVacio(nuevos)
                : previo + "/" + textoOVacio(nuevos);
        if (combinado.length() > MAX_LONGITUD_NFACTURA) {
            log.warn("N Factura excede {} caracteres y se trunca. Valor completo: {}",
                    MAX_LONGITUD_NFACTURA, combinado);
            return combinado.substring(0, MAX_LONGITUD_NFACTURA);
        }
        return combinado;
    }

    private String construirObservaciones(EnvioFactura envio, Anticipo anticipo, boolean confirmado) {
        // Una sola linea y lo mas corta posible: esta columna se lee en la lista de SharePoint,
        // donde el texto se corta, y cada rendicion anade otra. El detalle completo de la
        // lectura vive en envio_factura y en audit_log, que es donde hay que buscarlo.
        List<String> partes = new ArrayList<>();

        String refs = textoOVacio(envio.getReferenciasExtraidas());
        if (!refs.isBlank()) {
            partes.add("BL/BK " + refs);
        }
        partes.add("facturado " + (envio.getTotalExtraido() == null
                ? "0" : envio.getTotalExtraido().toPlainString()));

        if (Boolean.FALSE.equals(envio.getMontoCoincide()) && envio.getDiferencia() != null) {
            partes.add("dif. " + envio.getDiferencia().toPlainString()
                       + " sobre " + anticipo.getMoneda() + " "
                       + (anticipo.getImporte() == null ? "0" : anticipo.getImporte().toPlainString()));
        }
        if (Boolean.FALSE.equals(envio.getBlCoincide())) {
            partes.add("BL no coincide");
        }
        if (confirmado && envio.isRequirioConfirmacion()) {
            partes.add("confirmado con diferencias");
        }

        StringBuilder sb = new StringBuilder(String.join(" · ", partes));

        String nuevo = sb.toString();

        // Solo cuenta la ultima lectura. Cada vez que se corrige y se vuelve a rendir la factura
        // se anadia otra linea, y un anticipo rendido cuatro veces acababa con cuatro lecturas
        // casi identicas donde solo la ultima es verdad. Pero no se sobrescribe la columna
        // entera: puede traer notas escritas a mano desde la Power App de aprobacion, y esas no
        // son de PayControl. Se retiran solo las lineas que PayControl genero, en su formato
        // actual y en el anterior, y se conserva todo lo demas.
        String previo = anticipo.getObservaciones();
        if (previo == null || previo.isBlank()) {
            return nuevo;
        }
        List<String> ajenas = previo.lines()
                .filter(l -> !l.isBlank() && !LECTURA_DE_PAYCONTROL.matcher(l.strip()).find())
                .toList();
        return ajenas.isEmpty() ? nuevo : String.join("\n", ajenas) + "\n" + nuevo;
    }

    /**
     * Reconoce una linea de lectura escrita por PayControl: la actual («BL/BK X · facturado N»
     * o «facturado N · …») y la de antes del cambio de formato («BL/BKs encontrados: …»).
     */
    private static final java.util.regex.Pattern LECTURA_DE_PAYCONTROL = java.util.regex.Pattern.compile(
            "^(BL/BKs encontrados: |(BL/BK .+ · )?facturado -?\\d)");

    private static List<String> partir(String valor, String separador) {
        if (valor == null || valor.isBlank()) {
            return List.of();
        }
        return List.of(valor.split(java.util.regex.Pattern.quote(separador)));
    }

    private static final int MAX_COMENTARIO = 1000;

    /** Opcional: vacio cuenta como ausente, para no dejar eventos con un comentario en blanco. */
    private static String comentarioValido(String comentario) {
        if (comentario == null || comentario.isBlank()) {
            return null;
        }
        String limpio = comentario.strip();
        if (limpio.length() > MAX_COMENTARIO) {
            throw new ReglaNegocioException("comentario",
                    "El comentario admite hasta " + MAX_COMENTARIO + " caracteres");
        }
        return limpio;
    }

    private static String textoOVacio(String valor) {
        return valor == null ? "" : valor;
    }

    private static String recortar(String valor, int max) {
        if (valor == null) {
            return null;
        }
        return valor.length() <= max ? valor : valor.substring(0, max);
    }

    /** Consulta el ultimo analisis de un anticipo, para reanudar una confirmacion pendiente. */
    public Optional<EnvioFactura> ultimoEnvio(long anticipoId) {
        return envios.findByAnticipoSpIdOrderByCreadoEnDesc(anticipoId).stream().findFirst();
    }
}
