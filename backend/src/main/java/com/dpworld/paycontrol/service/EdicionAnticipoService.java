package com.dpworld.paycontrol.service;

import com.dpworld.paycontrol.domain.Anticipo;
import com.dpworld.paycontrol.graph.SharePointListClient;
import com.dpworld.paycontrol.repo.AnticipoRepository;
import com.dpworld.paycontrol.security.AuditService;
import com.dpworld.paycontrol.security.AuthenticatedUser;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Correccion de un anticipo devuelto por Costos.
 *
 * <p>Cuando Costos observa y devuelve, el problema suele ser un dato mal puesto —el BL equivocado,
 * el concepto que no corresponde, el cliente cambiado—, no el pago en si. Hasta ahora la unica
 * salida era volver a rendir con los mismos datos malos o registrar otro anticipo; esto permite
 * corregir el registro existente.
 *
 * <h2>Lo que no se puede tocar, y por que</h2>
 *
 * Importe, moneda, beneficiario, RUC y numero de cuenta definen el pago que ya se hizo: cambiarlos
 * despues convertiria el registro en otra cosa distinta de lo que se aprobo y se pago. Y el estado
 * de aprobacion, los aprobadores, {@code Asignado_a} y {@code decision_tomada} son el resultado de
 * la cadena de aprobacion: quien rinde no puede reescribir quien le aprobo ni darse por aprobado.
 *
 * <p>La lista de lo editable vive aqui, en el servidor, y no en el formulario: una interfaz que
 * solo deshabilita campos no impide nada a quien sepa mandar la peticion a mano.
 */
@Service
public class EdicionAnticipoService {

    private static final Logger log = LoggerFactory.getLogger(EdicionAnticipoService.class);

    /** Campos que quien rinde puede corregir, con su nombre interno en SharePoint. */
    private static final Map<String, String> EDITABLES = Map.of(
            "concepto", "Concepto",
            "tipoOperacion", "Tipodeoperaci_x00f3_n",
            "referenciaBl", "Referencia",
            "referenciaBk", "REFERENCIA_BK",
            "cliente", "Cliente",
            "sede", "Sede",
            "asumeLogistics", "Asume_Logistics");

    /** Solo se corrige lo devuelto por Costos; en el resto del recorrido el dato ya se dio por bueno. */
    private static final Set<String> ESTADOS_EDITABLES = Set.of(ExpedienteService.OBSERVADO_POR_COSTOS);

    private final AnticipoRepository anticipos;
    private final SharePointListClient listClient;
    private final ExpedienteService expedientes;
    private final IdentidadService identidad;
    private final AuditService audit;

    public EdicionAnticipoService(AnticipoRepository anticipos, SharePointListClient listClient,
                                  ExpedienteService expedientes, IdentidadService identidad,
                                  AuditService audit) {
        this.anticipos = anticipos;
        this.listClient = listClient;
        this.expedientes = expedientes;
        this.identidad = identidad;
        this.audit = audit;
    }

    /** Lo que se puede cambiar. Un campo nulo significa «dejalo como esta». */
    public record Cambios(String concepto, String tipoOperacion, String referenciaBl, String referenciaBk,
                          String cliente, String sede, String asumeLogistics, String comentario) {
    }

    public record Resultado(long anticipoSpId, List<String> camposCambiados, String estadoExpediente) {
    }

    /**
     * Aplica las correcciones en SharePoint y despues en el espejo, en ese orden: SharePoint es la
     * fuente de verdad, y escribir antes aqui dejaria el espejo contando algo que alla no paso.
     */
    @Transactional
    public Resultado editar(long anticipoSpId, Cambios cambios, AuthenticatedUser usuario) {
        Anticipo anticipo = cargarEditable(anticipoSpId, usuario);

        Map<String, Object> campos = new LinkedHashMap<>();
        List<String> cambiados = new java.util.ArrayList<>();

        aplicar(campos, cambiados, "concepto", cambios.concepto(), anticipo.getConcepto());
        aplicar(campos, cambiados, "tipoOperacion", cambios.tipoOperacion(), anticipo.getTipoOperacion());
        aplicar(campos, cambiados, "referenciaBl", cambios.referenciaBl(), anticipo.getReferenciaBl());
        aplicar(campos, cambiados, "referenciaBk", cambios.referenciaBk(), anticipo.getReferenciaBk());
        aplicar(campos, cambiados, "cliente", cambios.cliente(), anticipo.getCliente());
        aplicar(campos, cambiados, "asumeLogistics", cambios.asumeLogistics(), anticipo.getAsumeLogistics());
        if (cambios.sede() != null) {
            String sede = cambios.sede().trim().toUpperCase(java.util.Locale.ROOT);
            if (!Sedes.OPCIONES.contains(sede)) {
                throw new ReglaNegocioException("Sede no válida: use " + String.join(" o ", Sedes.OPCIONES));
            }
            aplicar(campos, cambiados, "sede", sede, anticipo.getSede());
        }

        if (campos.isEmpty()) {
            throw new ReglaNegocioException("No hay ningún cambio que guardar");
        }

        listClient.actualizarAnticipo(anticipoSpId, campos);

        // Espejo local, con los mismos valores que acaban de entrar en SharePoint.
        if (campos.containsKey("Concepto")) {
            anticipo.setConcepto(cambios.concepto().trim());
        }
        if (campos.containsKey("Tipodeoperaci_x00f3_n")) {
            anticipo.setTipoOperacion(cambios.tipoOperacion().trim());
        }
        if (campos.containsKey("Referencia")) {
            anticipo.setReferenciaBl(cambios.referenciaBl().trim());
        }
        if (campos.containsKey("REFERENCIA_BK")) {
            anticipo.setReferenciaBk(cambios.referenciaBk().trim());
        }
        if (campos.containsKey("Cliente")) {
            anticipo.setCliente(cambios.cliente().trim());
        }
        if (campos.containsKey("Sede")) {
            anticipo.setSede(cambios.sede().trim().toUpperCase(java.util.Locale.ROOT));
        }
        if (campos.containsKey("Asume_Logistics")) {
            anticipo.setAsumeLogistics(cambios.asumeLogistics().trim());
        }
        anticipos.save(anticipo);

        audit.ok(usuario.email(), "ANTICIPO_EDITADO", "anticipo/" + anticipoSpId,
                Map.of("campos", cambiados));
        log.info("Anticipo {} corregido por {}: {}", anticipoSpId, usuario.email(), cambiados);

        String detalle = "Corrigió " + String.join(", ", cambiados)
                + (cambios.comentario() == null || cambios.comentario().isBlank()
                   ? "" : ". " + cambios.comentario().trim());
        expedientes.anotar(anticipoSpId, "EDICION", detalle, usuario);

        return new Resultado(anticipoSpId, cambiados, expedientes.estadoActual(anticipoSpId));
    }

    /**
     * Responde a la observacion sin adjuntar factura nueva.
     *
     * <p>No todas las devoluciones piden otra factura: a veces basta explicar por que la que hay es
     * la correcta. Sin esta salida, la unica forma de contestar era volver a subir el mismo archivo.
     */
    @Transactional
    public Resultado responder(long anticipoSpId, String comentario, AuthenticatedUser usuario) {
        cargarEditable(anticipoSpId, usuario);
        if (comentario == null || comentario.trim().length() < 10) {
            throw new ReglaNegocioException("Escriba su respuesta (al menos 10 caracteres)");
        }
        expedientes.responderObservacion(anticipoSpId, comentario.trim(), usuario);
        audit.ok(usuario.email(), "OBSERVACION_RESPONDIDA", "anticipo/" + anticipoSpId, Map.of());
        return new Resultado(anticipoSpId, List.of(), expedientes.estadoActual(anticipoSpId));
    }

    // ---------------------------------------------------------------------------------

    private Anticipo cargarEditable(long anticipoSpId, AuthenticatedUser usuario) {
        Anticipo anticipo = anticipos.findById(anticipoSpId)
                .orElseThrow(() -> new ReglaNegocioException("El anticipo indicado no existe"));

        boolean permitido = identidad.puedeRendir(
                anticipo.getEmailUsuario(), anticipo.getSolicitante(), anticipo.getArea(),
                usuario.email(), usuario.isAdmin());
        if (!permitido) {
            audit.denegado(usuario.email(), "EDICION_AJENA", "anticipo/" + anticipoSpId, Map.of());
            throw new ReglaNegocioException(
                    "No puede corregir este anticipo: no lo registró usted ni se pidió a su nombre");
        }
        String estado = expedientes.estadoActual(anticipoSpId);
        if (!ESTADOS_EDITABLES.contains(estado)) {
            throw new ReglaNegocioException(
                    "Solo se puede corregir un anticipo devuelto por Costos; este está en «"
                    + ExpedienteService.etiqueta(estado) + "»");
        }
        return anticipo;
    }

    private static void aplicar(Map<String, Object> campos, List<String> cambiados,
                                String clave, String nuevo, String actual) {
        if (nuevo == null) {
            return;
        }
        String limpio = nuevo.trim();
        if (limpio.equals(actual == null ? "" : actual.trim())) {
            return;
        }
        campos.put(EDITABLES.get(clave), limpio);
        cambiados.add(clave);
    }

    /** Lo corregible, en el orden en que lo pinta el formulario. */
    public static List<String> camposEditables() {
        return List.of("concepto", "tipoOperacion", "referenciaBl", "referenciaBk", "cliente",
                "sede", "asumeLogistics");
    }

    /** Lo que el formulario debe mostrar bloqueado. Se expone para que interfaz y servidor no discrepen. */
    public static Set<String> camposBloqueados() {
        return new LinkedHashSet<>(List.of("importe", "moneda", "razonSocial", "rucBeneficiario",
                "cuentaCorriente", "statusAprob", "aprobadores", "asignadoA", "decisionTomada"));
    }
}
