package com.dpworld.paycontrol.service;

import com.dpworld.paycontrol.domain.Anticipo;
import com.dpworld.paycontrol.graph.SharePointListClient;
import com.dpworld.paycontrol.repo.AnticipoRepository;
import com.dpworld.paycontrol.repo.CatalogoRepository;
import com.dpworld.paycontrol.security.AuditService;
import com.dpworld.paycontrol.security.AuthenticatedUser;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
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
 * el concepto que no corresponde, el cliente cambiado—, no el pago en si. Esto permite corregir el
 * registro existente en vez de volver a rendir con los mismos datos malos.
 *
 * <h2>Lo que no se puede tocar, y por que</h2>
 *
 * Importe, moneda, beneficiario, RUC y numero de cuenta definen el pago que ya se hizo: cambiarlos
 * despues convertiria el registro en otra cosa distinta de lo que se aprobo y se pago. Y el estado
 * de aprobacion, los aprobadores, {@code Asignado_a} y {@code decision_tomada} son el resultado de
 * la cadena de aprobacion: quien rinde no puede reescribir quien le aprobo ni darse por aprobado.
 *
 * <h2>Mismas reglas que el alta</h2>
 *
 * Lo corregido pasa por las mismas comprobaciones que al registrar: concepto del catalogo del
 * area, cliente del catalogo, tipo de operacion de la lista del area, sede de las admitidas. Una
 * correccion que aceptara lo que el alta rechaza seria una puerta trasera para meter datos que el
 * formulario no deja poner.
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
            "sede", "Sede");

    /** Tipos de operacion admitidos, los mismos que ofrece el formulario de alta. */
    static final List<String> TIPOS_FFWW = List.of("Marítimo", "Aéreo");
    static final List<String> TIPOS_GENERALES = List.of("Importación", "Exportación", "No aplica");

    /** Solo se corrige lo devuelto por Costos; en el resto del recorrido el dato ya se dio por bueno. */
    private static final Set<String> ESTADOS_EDITABLES = Set.of(ExpedienteService.OBSERVADO_POR_COSTOS);

    private final AnticipoRepository anticipos;
    private final SharePointListClient listClient;
    private final ExpedienteService expedientes;
    private final IdentidadService identidad;
    private final AuditService audit;
    private final CatalogoRepository catalogos;

    public EdicionAnticipoService(AnticipoRepository anticipos, SharePointListClient listClient,
                                  ExpedienteService expedientes, IdentidadService identidad,
                                  AuditService audit, CatalogoRepository catalogos) {
        this.anticipos = anticipos;
        this.listClient = listClient;
        this.expedientes = expedientes;
        this.identidad = identidad;
        this.audit = audit;
        this.catalogos = catalogos;
    }

    /**
     * Lo que se puede cambiar. Un campo nulo significa «dejalo como esta».
     *
     * @param conceptoPersonalizado texto propio, solo para conceptos que lo admiten
     */
    public record Cambios(String concepto, String conceptoPersonalizado, String tipoOperacion,
                          String referenciaBl, String referenciaBk, String cliente, String sede,
                          String comentario) {
    }

    public record Resultado(long anticipoSpId, List<String> camposCambiados, String estadoExpediente) {
    }

    public record ConceptoOpcion(String etiqueta, boolean permiteTextoLibre) {
    }

    /**
     * Opciones validas para corregir un anticipo concreto.
     *
     * <p>Las da el servidor porque dependen del area del anticipo, que el servidor conoce y el
     * formulario tendria que deducir. Asi la interfaz ofrece exactamente lo que despues se acepta.
     */
    public record Opciones(List<String> editables, Set<String> bloqueados, List<ConceptoOpcion> conceptos,
                           List<String> tiposOperacion, List<String> sedes, boolean ffww,
                           boolean pideTipoOperacion) {
    }

    public Opciones opciones(long anticipoSpId, AuthenticatedUser usuario) {
        Anticipo anticipo = cargarEditable(anticipoSpId, usuario);
        CatalogoRepository.AreaGeneral area = areaDe(anticipo);
        List<ConceptoOpcion> conceptos = new ArrayList<>();
        for (CatalogoRepository.Concepto c : catalogos.conceptosDe(area.clave())) {
            conceptos.add(new ConceptoOpcion(c.etiqueta(), c.permiteTextoLibre()));
        }
        boolean ffww = esFfww(area);
        return new Opciones(camposEditables(), camposBloqueados(), conceptos,
                ffww ? TIPOS_FFWW : TIPOS_GENERALES, Sedes.OPCIONES, ffww,
                "COMPLETO".equalsIgnoreCase(area.formulario()));
    }

    /**
     * Aplica las correcciones.
     *
     * <p>El orden importa. Primero se valida todo y se deja constancia en el expediente, dentro de
     * la transaccion; despues se escribe en SharePoint; al final, el espejo. Si SharePoint falla,
     * la transaccion deshace la constancia y no queda nada a medias. La version del 21/09 escribia
     * SharePoint primero: cuando fallo el evento, el cambio ya estaba en SharePoint y la pantalla
     * decia que no se habia guardado.
     */
    @Transactional
    public Resultado editar(long anticipoSpId, Cambios cambios, AuthenticatedUser usuario) {
        Anticipo anticipo = cargarEditable(anticipoSpId, usuario);
        CatalogoRepository.AreaGeneral area = areaDe(anticipo);

        Map<String, Object> campos = new LinkedHashMap<>();
        Map<String, String> nuevos = new LinkedHashMap<>();
        List<String> cambiados = new ArrayList<>();

        // 1. Validar, con las mismas reglas que el alta.
        if (cambios.concepto() != null) {
            String efectivo = conceptoValido(area, cambios.concepto(), cambios.conceptoPersonalizado());
            aplicar(campos, nuevos, cambiados, "concepto", efectivo, anticipo.getConcepto());
        }
        if (cambios.tipoOperacion() != null) {
            List<String> validos = esFfww(area) ? TIPOS_FFWW : TIPOS_GENERALES;
            String tipo = cambios.tipoOperacion().trim();
            if (!validos.contains(tipo)) {
                throw new ReglaNegocioException("tipoOperacion",
                        "Tipo de operación no válido para esta área: use " + String.join(", ", validos));
            }
            aplicar(campos, nuevos, cambiados, "tipoOperacion", tipo, anticipo.getTipoOperacion());
        }
        if (cambios.referenciaBl() != null) {
            if (cambios.referenciaBl().isBlank()) {
                throw new ReglaNegocioException("referenciaBl", "Indique al menos un BL");
            }
            aplicar(campos, nuevos, cambiados, "referenciaBl", cambios.referenciaBl(), anticipo.getReferenciaBl());
        }
        if (cambios.referenciaBk() != null) {
            String bk = cambios.referenciaBk().isBlank() ? "No aplica" : cambios.referenciaBk();
            aplicar(campos, nuevos, cambiados, "referenciaBk", bk, anticipo.getReferenciaBk());
        }
        if (cambios.cliente() != null) {
            String cliente = cambios.cliente().trim();
            if (!cliente.isEmpty() && !catalogos.existeValor("CLIENTE", cliente)) {
                throw new ReglaNegocioException("cliente", "El cliente indicado no está en el catálogo");
            }
            aplicar(campos, nuevos, cambiados, "cliente", cliente.isEmpty() ? "No aplica" : cliente,
                    anticipo.getCliente());
        }
        if (cambios.sede() != null) {
            String sede = cambios.sede().trim().toUpperCase(Locale.ROOT);
            if (!Sedes.OPCIONES.contains(sede)) {
                throw new ReglaNegocioException("sede", "Sede no válida: use " + String.join(" o ", Sedes.OPCIONES));
            }
            aplicar(campos, nuevos, cambiados, "sede", sede, anticipo.getSede());
        }

        if (campos.isEmpty()) {
            throw new ReglaNegocioException("No hay ningún cambio que guardar");
        }

        // 2. Constancia en el expediente, antes de tocar SharePoint (ver javadoc).
        String detalle = "Corrigió " + String.join(", ", cambiados)
                + (cambios.comentario() == null || cambios.comentario().isBlank()
                   ? "" : ". " + cambios.comentario().trim());
        expedientes.anotar(anticipoSpId, "EDICION", detalle, usuario);

        // 3. SharePoint, la fuente de verdad.
        listClient.actualizarAnticipo(anticipoSpId, campos);

        // 4. Espejo local, con los mismos valores que acaban de entrar en SharePoint.
        nuevos.forEach((clave, valor) -> {
            switch (clave) {
                case "concepto" -> anticipo.setConcepto(valor);
                case "tipoOperacion" -> anticipo.setTipoOperacion(valor);
                case "referenciaBl" -> anticipo.setReferenciaBl(valor);
                case "referenciaBk" -> anticipo.setReferenciaBk(valor);
                case "cliente" -> anticipo.setCliente(valor);
                case "sede" -> anticipo.setSede(valor);
                default -> { }
            }
        });
        anticipos.save(anticipo);

        audit.ok(usuario.email(), "ANTICIPO_EDITADO", "anticipo/" + anticipoSpId, Map.of("campos", cambiados));
        log.info("Anticipo {} corregido por {}: {}", anticipoSpId, usuario.email(), cambiados);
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
            throw new ReglaNegocioException("comentario", "Escriba su respuesta (al menos 10 caracteres)");
        }
        expedientes.responderObservacion(anticipoSpId, comentario.trim(), usuario);
        audit.ok(usuario.email(), "OBSERVACION_RESPONDIDA", "anticipo/" + anticipoSpId, Map.of());
        return new Resultado(anticipoSpId, List.of(), expedientes.estadoActual(anticipoSpId));
    }

    // ---------------------------------------------------------------------------------

    private String conceptoValido(CatalogoRepository.AreaGeneral area, String etiqueta, String personalizado) {
        CatalogoRepository.Concepto concepto = catalogos.concepto(area.clave(), etiqueta.trim())
                .orElseThrow(() -> new ReglaNegocioException("concepto",
                        "El concepto no está disponible para esta área"));
        if (concepto.permiteTextoLibre()) {
            if (personalizado == null || personalizado.isBlank()) {
                throw new ReglaNegocioException("conceptoPersonalizado", "Describa el concepto");
            }
            return personalizado.trim();
        }
        if (personalizado != null && !personalizado.isBlank()) {
            throw new ReglaNegocioException("conceptoPersonalizado", "Este concepto no admite texto libre");
        }
        return concepto.etiqueta();
    }

    /** El anticipo guarda la etiqueta del area; el catalogo se consulta por clave. */
    private CatalogoRepository.AreaGeneral areaDe(Anticipo anticipo) {
        String etiqueta = anticipo.getAreaGeneral() == null ? "" : anticipo.getAreaGeneral().trim();
        return catalogos.areasGenerales().stream()
                .filter(a -> a.etiqueta().equalsIgnoreCase(etiqueta) || a.clave().equalsIgnoreCase(etiqueta))
                .findFirst()
                .orElseThrow(() -> new ReglaNegocioException(
                        "El área «" + etiqueta + "» de este anticipo no está en el catálogo; no se puede corregir"));
    }

    private static boolean esFfww(CatalogoRepository.AreaGeneral area) {
        return "FFWW".equalsIgnoreCase(area.clave()) || "FFWD".equalsIgnoreCase(area.clave());
    }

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
                    "Solo se puede corregir un anticipo devuelto por Costos; este está «"
                    + ExpedienteService.etiqueta(estado) + "»");
        }
        return anticipo;
    }

    private static void aplicar(Map<String, Object> campos, Map<String, String> nuevos, List<String> cambiados,
                                String clave, String nuevo, String actual) {
        String limpio = nuevo.trim();
        if (limpio.equals(actual == null ? "" : actual.trim())) {
            return;
        }
        campos.put(EDITABLES.get(clave), limpio);
        nuevos.put(clave, limpio);
        cambiados.add(clave);
    }

    /** Lo corregible, en el orden en que lo pinta el formulario. */
    public static List<String> camposEditables() {
        return List.of("concepto", "tipoOperacion", "referenciaBl", "referenciaBk", "cliente", "sede");
    }

    /** Lo que el formulario debe mostrar bloqueado. Se expone para que interfaz y servidor no discrepen. */
    public static Set<String> camposBloqueados() {
        return new LinkedHashSet<>(List.of("importe", "moneda", "razonSocial", "rucBeneficiario",
                "cuentaCorriente", "statusAprob", "aprobadores", "asignadoA", "decisionTomada"));
    }
}
