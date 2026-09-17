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

    private final AnticipoRepository anticipos;
    private final EnvioFacturaRepository envios;
    private final FacturaExtraidaRepository extraidas;
    private final FacturaStagingRepository staging;
    private final GeminiFacturaClient gemini;
    private final SharePointRestClient sharePointRest;
    private final SharePointListClient listClient;
    private final BloqueoService bloqueos;
    private final AuditService audit;
    private final PaycontrolProperties props;
    private final IdentidadService identidad;
    private final ExpedienteService expedientes;
    private final DocumentoService documentos;

    public FacturaService(AnticipoRepository anticipos,
                          EnvioFacturaRepository envios,
                          FacturaExtraidaRepository extraidas,
                          FacturaStagingRepository staging,
                          GeminiFacturaClient gemini,
                          SharePointRestClient sharePointRest,
                          SharePointListClient listClient,
                          BloqueoService bloqueos,
                          AuditService audit,
                          PaycontrolProperties props,
                          IdentidadService identidad,
                          ExpedienteService expedientes,
                          DocumentoService documentos) {
        this.identidad = identidad;
        this.expedientes = expedientes;
        this.documentos = documentos;
        this.anticipos = anticipos;
        this.envios = envios;
        this.extraidas = extraidas;
        this.staging = staging;
        this.gemini = gemini;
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

    public record Analisis(long envioId, String estado, int archivos,
                           BigDecimal importeAnticipo, BigDecimal totalFacturado, BigDecimal diferencia,
                           boolean montoCoincide, boolean blCoincide,
                           List<String> numerosFactura, List<String> referencias,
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

        EnvioFactura envio = new EnvioFactura();
        envio.setAnticipoSpId(anticipoId);
        envio.setEmailUsuario(usuario.email());
        envio.setArchivos(archivos.size());
        envio.setImporteAnticipo(anticipo.getImporte());
        envio.setComentario(comentarioValido(comentario));
        envio = envios.save(envio);

        BigDecimal total = BigDecimal.ZERO;
        LinkedHashSet<String> numeros = new LinkedHashSet<>();
        LinkedHashSet<String> referencias = new LinkedHashSet<>();
        boolean huboLecturaFallida = false;
        String motivoLectura = null;

        for (MultipartFile archivo : archivos) {
            byte[] contenido = leer(archivo);
            String nombre = SharePointRestClient.sanearNombre(archivo.getOriginalFilename());

            staging.guardar(envio.getId(), nombre, archivo.getContentType(), contenido);

            GeminiFacturaClient.Resultado lectura =
                    gemini.extraer(nombre, contenido, archivo.getContentType());

            if (!lectura.exito() || lectura.facturas().isEmpty()) {
                huboLecturaFallida = true;
                // Se guarda el motivo del primero que falla. Sin el, un envio con la lectura
                // automatica apagada produce las mismas tres discrepancias que un PDF ilegible,
                // y quien rinde no puede distinguir un problema suyo de una funcion desactivada.
                if (motivoLectura == null && lectura.error() != null) {
                    motivoLectura = lectura.error();
                }
            }

            for (GeminiFacturaClient.FacturaLeida f : lectura.facturas()) {
                FacturaExtraida registro = new FacturaExtraida();
                registro.setAnticipoSpId(anticipoId);
                registro.setEnvioId(envio.getId());
                registro.setArchivoNombre(nombre);
                registro.setNumeroFactura(f.numeroFactura());
                registro.setTotal(f.total());
                registro.setShippingReference(f.shippingReference());
                registro.setRespuestaCruda(lectura.respuestaCruda());
                extraidas.save(registro);

                if (f.total() != null) {
                    total = total.add(f.total());
                }
                if (f.numeroFactura() != null) {
                    numeros.add(f.numeroFactura());
                }
                if (f.shippingReference() != null) {
                    referencias.add(f.shippingReference());
                }
            }
        }

        total = total.setScale(2, RoundingMode.HALF_UP);

        // Conciliacion
        BigDecimal importe = anticipo.getImporte() == null ? BigDecimal.ZERO : anticipo.getImporte();
        BigDecimal diferencia = total.subtract(importe).setScale(2, RoundingMode.HALF_UP);
        boolean montoCoincide = dentroDeTolerancia(total, importe);
        boolean blCoincide = referenciaCoincide(referencias, anticipo);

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
                    "El total facturado (%s %s) no coincide con el anticipo (%s %s). Diferencia: %s %s.",
                    anticipo.getMoneda(), total.toPlainString(),
                    anticipo.getMoneda(), importe.toPlainString(),
                    anticipo.getMoneda(), diferencia.toPlainString())));
        }
        if (!blCoincide) {
            discrepancias.add(new Discrepancia("BL", referencias.isEmpty()
                    ? "No se detectó ninguna referencia de embarque (BL/Booking) en las facturas."
                    : "La referencia de las facturas (" + String.join(", ", referencias)
                      + ") no coincide con la del anticipo (" + textoOVacio(anticipo.getReferenciaBl()) + ")."));
        }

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

        return new Analisis(envio.getId(), envio.getEstado(), archivos.size(), importe, total, diferencia,
                montoCoincide, blCoincide, new ArrayList<>(numeros), new ArrayList<>(referencias),
                discrepancias,
                "Se detectaron diferencias. Revise el detalle y confirme si desea enviar las facturas de todos modos.",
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

            // 7. Si el usuario ya no tiene pendientes, se levanta el bloqueo.
            bloqueos.levantarBloqueosAutomaticos(usuario.email());

            audit.ok(usuario.email(), "FACTURA_ENVIADA", "anticipo/" + anticipo.getSpId(), Map.of(
                    "envio", envioId,
                    "archivos", archivos.size(),
                    "estado", estado,
                    "confirmadoConDiferencias", confirmado && envio.isRequirioConfirmacion()));

            return new Analisis(envioId, EnvioFactura.COMPLETADO, archivos.size(),
                    envio.getImporteAnticipo(), envio.getTotalExtraido(), envio.getDiferencia(),
                    Boolean.TRUE.equals(envio.getMontoCoincide()),
                    Boolean.TRUE.equals(envio.getBlCoincide()),
                    partir(envio.getNumerosFactura(), "/"),
                    partir(envio.getReferenciasExtraidas(), " - "),
                    List.of(),
                    "Las facturas se enviaron correctamente. El anticipo quedó como '" + estado + "'.",
                    false);

        } catch (Exception e) {
            envio.setEstado(EnvioFactura.FALLIDO);
            envio.setError(recortar(e.getMessage(), 500));
            envios.save(envio);
            log.error("Fallo el envio de facturas del anticipo {}: {}", anticipo.getSpId(), e.getMessage());
            throw e;
        }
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
                usuario.email(), usuario.isAdmin());
        if (!permitido) {
            audit.denegado(usuario.email(), "FACTURA_ACCESO_AJENO", "anticipo/" + anticipoId, Map.of());
            throw new ReglaNegocioException(
                    "No puede rendir este anticipo: no lo registro usted ni se pidio a su nombre");
        }
        if ("Anulado".equalsIgnoreCase(String.valueOf(anticipo.getEstado()))) {
            throw new ReglaNegocioException("El anticipo está anulado");
        }
        return anticipo;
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
            // el cliente. Se comprueba la firma real del fichero.
            byte[] cabecera = new byte[5];
            try (var in = archivo.getInputStream()) {
                int leidos = in.read(cabecera);
                if (leidos < 5 || cabecera[0] != '%' || cabecera[1] != 'P'
                        || cabecera[2] != 'D' || cabecera[3] != 'F') {
                    throw new ReglaNegocioException("El archivo '" + archivo.getOriginalFilename()
                            + "' no es un PDF válido");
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
    private boolean dentroDeTolerancia(BigDecimal total, BigDecimal importe) {
        if (total == null || importe == null || importe.signum() == 0) {
            return false;
        }
        BigDecimal diferencia = total.subtract(importe).abs();
        if (diferencia.compareTo(props.gemini().toleranciaAbsoluta()) <= 0) {
            return true;
        }
        BigDecimal relativa = diferencia.divide(importe.abs(), 6, RoundingMode.HALF_UP);
        return relativa.compareTo(props.gemini().toleranciaRelativa()) <= 0;
    }

    /**
     * Compara las referencias leidas con el BL y el BK del anticipo. Se normaliza a
     * alfanumerico en mayusculas porque las facturas escriben el mismo BL con guiones,
     * espacios o barras segun el emisor.
     */
    private boolean referenciaCoincide(java.util.Set<String> referencias, Anticipo anticipo) {
        if (referencias.isEmpty()) {
            return false;
        }
        String bl = normalizar(anticipo.getReferenciaBl());
        String bk = normalizar(anticipo.getReferenciaBk());
        if (bl.isEmpty() && bk.isEmpty()) {
            return false;
        }
        for (String referencia : referencias) {
            String r = normalizar(referencia);
            if (r.isEmpty()) {
                continue;
            }
            // El BL del anticipo puede concatenar varios separados por ' - '.
            if ((!bl.isEmpty() && (bl.contains(r) || r.contains(bl)))
                    || (!bk.isEmpty() && (bk.contains(r) || r.contains(bk)))) {
                return true;
            }
        }
        return false;
    }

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
