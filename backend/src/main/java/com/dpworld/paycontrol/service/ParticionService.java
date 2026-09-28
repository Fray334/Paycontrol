package com.dpworld.paycontrol.service;

import com.dpworld.paycontrol.config.PaycontrolProperties;
import com.dpworld.paycontrol.domain.Anticipo;
import com.dpworld.paycontrol.graph.SharePointListClient;
import com.dpworld.paycontrol.graph.SharePointRestClient;
import com.dpworld.paycontrol.repo.AnticipoRepository;
import com.dpworld.paycontrol.security.AuditService;
import com.dpworld.paycontrol.security.AuthenticatedUser;
import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Rendido parcial (fase 6, docs/specs/rendido-parcial.md).
 *
 * <p>Un anticipo rendido por menos de su importe se parte en dos elementos de SharePoint: el
 * original se queda con lo rendido —importe facturado y codigo con sufijo— y sigue su camino con
 * la factura; el saldo pasa a un elemento nuevo, copia del original con otro codigo e importe,
 * pendiente de factura y con plazo propio.
 *
 * <p>El saldo se crea ya «Approved» y los aprobadores se le ponen despues: el flujo de aprobacion
 * solo arranca con aprobadores y «Pending Approval», asi que no se dispara una segunda aprobacion.
 *
 * <p>El registro de la particion se escribe en transacciones propias: si un paso posterior falla y
 * la rendicion se revierte, tiene que quedar constancia de que el saldo ya existe en SharePoint, o
 * un reintento crearia otro.
 */
@Service
public class ParticionService {

    private static final Logger log = LoggerFactory.getLogger(ParticionService.class);

    /** Lo que la particion decide y no se copia del original. */
    private static final Set<String> NO_COPIAR = Set.of("C_x00f3_digoAnticipo", "Importe", "Estado",
            "factura_subida", "NFactura", "Observaciones", "Status_aprob", "Attachments", "ContentType");
    private static final Set<String> TIPOS_COPIABLES =
            Set.of("text", "number", "currency", "boolean", "dateTime", "choice");
    private static final Pattern SUFIJO = Pattern.compile("-(\\d+)$");
    private static final DateTimeFormatter DIA = DateTimeFormatter.ofPattern("dd/MM/yyyy");

    public record Particion(long id, String raizCodigo, long originalSpId, Long saldoSpId, BigDecimal importeAntes,
                            BigDecimal importeRendido, BigDecimal importeSaldo, String moneda,
                            String codigoOriginalAntes, String codigoOriginalDespues, String codigoSaldo,
                            String estado, String error, String creadoPor, Instant creadoEn,
                            String estadoSaldo, String cierreVia, String cierreMotivo, String cerradoPor) {
    }

    /** Lo que se crea al partir, para decirlo en pantalla. */
    public record Resultado(long particionId, String codigoOriginal, String codigoSaldo, BigDecimal saldo) {
    }

    private final AnticipoRepository anticipos;
    private final SharePointListClient listClient;
    private final SharePointRestClient sharePointRest;
    private final SincronizacionService sincronizacion;
    private final AuditService audit;
    private final JdbcClient jdbc;
    private final PaycontrolProperties props;
    private final TransactionTemplate aparte;

    public ParticionService(AnticipoRepository anticipos, SharePointListClient listClient,
                            SharePointRestClient sharePointRest, SincronizacionService sincronizacion,
                            AuditService audit, JdbcClient jdbc, PaycontrolProperties props,
                            PlatformTransactionManager transacciones) {
        this.anticipos = anticipos;
        this.listClient = listClient;
        this.sharePointRest = sharePointRest;
        this.sincronizacion = sincronizacion;
        this.audit = audit;
        this.jdbc = jdbc;
        this.props = props;
        this.aparte = new TransactionTemplate(transacciones);
        this.aparte.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /** Solo se parte lo aprobado y enviado a contabilidad, que es lo que ya se pudo pagar. */
    public static String motivoNoPartible(Anticipo a) {
        if (!"Approved".equals(a.getStatusAprob()) || !a.isPdfGenerado()) {
            return "Solo se puede rendir en parte un anticipo aprobado y enviado a contabilidad";
        }
        if (a.getImporte() == null || a.getImporte().signum() <= 0) {
            return "El anticipo no tiene importe";
        }
        return null;
    }

    // ---------------------------------------------------------------------------------
    // Partir
    // ---------------------------------------------------------------------------------

    /**
     * Crea el saldo y ajusta el original. La rendicion de la factura del original la hace despues
     * FacturaService, como cualquier otra. Modifica la entidad {@code original} que recibe, que es
     * la que esa rendicion guardara: si se ajustara por otra via, la rendicion la pisaria con el
     * importe viejo.
     */
    public Resultado partir(Anticipo original, BigDecimal rendido, AuthenticatedUser usuario) {
        String noPartible = motivoNoPartible(original);
        if (noPartible != null) {
            throw new ReglaNegocioException(noPartible);
        }
        BigDecimal importe = original.getImporte().setScale(2, RoundingMode.HALF_UP);
        BigDecimal parte = rendido.setScale(2, RoundingMode.HALF_UP);
        if (parte.signum() <= 0 || parte.compareTo(importe) >= 0) {
            throw new ReglaNegocioException("Lo facturado tiene que ser menor que el importe para rendir en parte");
        }
        BigDecimal saldo = importe.subtract(parte);

        // Codigos: numeracion plana sobre la raiz (VB4094-06-26-1, -2, -3...).
        Optional<String> raizPrevia = raizDe(original.getSpId());
        String codigoAntes = original.getCodigoAnticipo() == null ? "#" + original.getSpId() : original.getCodigoAnticipo();
        String raiz = raizPrevia.orElse(codigoAntes);
        String codigoOriginal = raizPrevia.isPresent() ? codigoAntes : raiz + "-1";
        int siguiente = Math.max(ultimoNumero(raiz), numero(codigoOriginal)) + 1;
        String codigoSaldo = raiz + "-" + siguiente;

        long id = aparte.execute(s -> jdbc.sql("""
                        INSERT INTO particion (raiz_codigo, original_sp_id, importe_antes, importe_rendido, importe_saldo,
                                               moneda, codigo_original_antes, codigo_original_despues, codigo_saldo,
                                               creado_por)
                        VALUES (:raiz, :original, :antes, :rendido, :saldo, :moneda, :codAntes, :codDespues, :codSaldo, :por)
                        RETURNING id
                        """)
                .param("raiz", raiz).param("original", original.getSpId())
                .param("antes", importe).param("rendido", parte).param("saldo", saldo)
                .param("moneda", original.getMoneda(), java.sql.Types.VARCHAR)
                .param("codAntes", codigoAntes).param("codDespues", codigoOriginal).param("codSaldo", codigoSaldo)
                .param("por", usuario.email())
                .query(Long.class).single());

        try {
            // 1. El saldo: si esto falla no se ha tocado nada.
            long saldoId = crearSaldo(original, saldo, codigoSaldo, codigoOriginal);
            anotar(id, "SALDO_CREADO", saldoId, null);

            // 2. El original: importe y codigo.
            ajustarOriginal(original, parte, codigoOriginal);
            anotar(id, "ORIGINAL_AJUSTADO", saldoId, null);

            // 3. El saldo al espejo ya, para que se vea y cuente sin esperar a la sincronizacion.
            try {
                sincronizacion.refrescarAnticipo(saldoId);
            } catch (Exception e) {
                log.warn("El saldo {} se vera en la siguiente sincronizacion: {}", saldoId, e.getMessage());
            }
            audit.ok(usuario.email(), "ANTICIPO_PARTIDO", "anticipo/" + original.getSpId(), Map.of(
                    "particion", id, "saldo", saldoId, "codigoSaldo", codigoSaldo,
                    "importeAntes", importe, "rendido", parte, "importeSaldo", saldo));
            log.info("Anticipo {} partido: {} por {} y saldo {} por {}", original.getSpId(), codigoOriginal, parte,
                    codigoSaldo, saldo);
            return new Resultado(id, codigoOriginal, codigoSaldo, saldo);
        } catch (RuntimeException e) {
            anotarError(id, e.getMessage());
            log.error("Fallo la particion {} del anticipo {}: {}", id, original.getSpId(), e.getMessage());
            throw new ReglaNegocioException("No se pudo rendir en parte: " + e.getMessage()
                    + ". Quedó registrado en Administración → Particiones.");
        }
    }

    /** Tras rendir la factura de un original partido, su particion queda completa. */
    public void marcarRendido(long originalSpId) {
        aparte.executeWithoutResult(s -> jdbc.sql("""
                        UPDATE particion SET estado = 'COMPLETA', completado_en = NOW(), error = NULL
                        WHERE original_sp_id = :id AND estado = 'ORIGINAL_AJUSTADO'
                        """)
                .param("id", originalSpId).update());
    }

    /**
     * Reintenta una particion que quedo a medias con el saldo ya creado: ajusta el original. La
     * factura se rinde despues de la forma normal, y como el importe ya es el facturado, cuadra.
     * Una particion sin saldo creado no se reintenta sola: no se sabe si SharePoint lo llego a crear.
     */
    public void reintentar(long particionId, AuthenticatedUser admin) {
        Particion p = listar().stream().filter(x -> x.id() == particionId).findFirst()
                .orElseThrow(() -> new ReglaNegocioException("La partición no existe"));
        if ("INICIADA".equals(p.estado())) {
            throw new ReglaNegocioException("El saldo no llegó a registrarse: revise en SharePoint si existe "
                    + p.codigoSaldo() + " antes de volver a rendir");
        }
        if (!"SALDO_CREADO".equals(p.estado())) {
            throw new ReglaNegocioException("Esta partición no necesita reintento («" + p.estado() + "»)");
        }
        Anticipo original = anticipos.findById(p.originalSpId())
                .orElseThrow(() -> new ReglaNegocioException("El anticipo original ya no existe"));
        ajustarOriginal(original, p.importeRendido(), p.codigoOriginalDespues());
        anotar(particionId, "ORIGINAL_AJUSTADO", p.saldoSpId(), null);
        audit.ok(admin.email(), "PARTICION_REINTENTADA", "particion/" + particionId, Map.of());
    }

    // ---------------------------------------------------------------------------------
    // Consulta
    // ---------------------------------------------------------------------------------

    public List<Particion> listar() {
        return jdbc.sql("""
                        SELECT p.*, s.estado AS estado_saldo,
                               c.via AS cierre_via, c.motivo AS cierre_motivo, c.cerrado_por
                        FROM particion p
                        LEFT JOIN anticipo s ON s.sp_id = p.saldo_sp_id
                        LEFT JOIN LATERAL (SELECT via, motivo, cerrado_por FROM cierre_saldo
                                           WHERE anticipo_sp_id = p.saldo_sp_id ORDER BY id DESC LIMIT 1) c ON TRUE
                        ORDER BY p.creado_en DESC
                        """)
                .query((rs, n) -> new Particion(rs.getLong("id"), rs.getString("raiz_codigo"),
                        rs.getLong("original_sp_id"), (Long) rs.getObject("saldo_sp_id"),
                        rs.getBigDecimal("importe_antes"), rs.getBigDecimal("importe_rendido"),
                        rs.getBigDecimal("importe_saldo"), rs.getString("moneda"),
                        rs.getString("codigo_original_antes"), rs.getString("codigo_original_despues"),
                        rs.getString("codigo_saldo"), rs.getString("estado"), rs.getString("error"),
                        rs.getString("creado_por"), rs.getTimestamp("creado_en").toInstant(),
                        rs.getString("estado_saldo"), rs.getString("cierre_via"), rs.getString("cierre_motivo"),
                        rs.getString("cerrado_por")))
                .list();
    }

    public record SaldoAbierto(long spId, String codigo, String codigoOriginal, String razonSocial, String moneda,
                               java.math.BigDecimal importe, String solicitante, String emailUsuario, Instant desde) {
    }

    /** Saldos de particion aun sin rendir ni cerrar: los que Costos puede cerrar sin factura. */
    public List<SaldoAbierto> saldosAbiertos() {
        return jdbc.sql("""
                        SELECT a.sp_id, a.codigo_anticipo, p.codigo_original_despues, a.razon_social, a.moneda,
                               a.importe, a.solicitante, a.email_usuario, p.creado_en
                        FROM particion p
                        JOIN anticipo a ON a.sp_id = p.saldo_sp_id
                        JOIN v_situacion_anticipo s ON s.sp_id = a.sp_id
                        WHERE s.situacion IN ('PENDIENTE_FACTURA', 'PAGO_POR_CONFIRMAR')
                        ORDER BY p.creado_en
                        """)
                .query((rs, n) -> new SaldoAbierto(rs.getLong("sp_id"), rs.getString("codigo_anticipo"),
                        rs.getString("codigo_original_despues"), rs.getString("razon_social"), rs.getString("moneda"),
                        rs.getBigDecimal("importe"), rs.getString("solicitante"), rs.getString("email_usuario"),
                        rs.getTimestamp("creado_en").toInstant()))
                .list();
    }

    /** Cierto si el anticipo es el saldo de una particion. */
    public boolean esSaldo(long spId) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM particion WHERE saldo_sp_id = :id)")
                .param("id", spId).query(Boolean.class).single();
    }

    // ---------------------------------------------------------------------------------
    // Interno
    // ---------------------------------------------------------------------------------

    /**
     * El saldo es una copia del original en SharePoint: todas las columnas escribibles, salvo lo
     * que decide la particion. Primero los campos, ya «Approved»; despues las personas, entre ellas
     * los aprobadores; por ultimo las constancias de pago adjuntas.
     */
    private long crearSaldo(Anticipo original, BigDecimal saldo, String codigoSaldo, String codigoOriginal) {
        String lista = props.graph().lists().anticipos();
        JsonNode f = listClient.obtenerElemento(lista, original.getSpId()).path("fields");
        Map<String, Object> campos = new LinkedHashMap<>();
        Map<String, Object> personas = new LinkedHashMap<>();
        List<String> omitidas = new ArrayList<>();
        for (SharePointListClient.ColumnaInfo c : listClient.columnasDe(lista)) {
            String n = c.nombreInterno();
            if (n == null || c.soloLectura() || NO_COPIAR.contains(n)) {
                continue;
            }
            if (TIPOS_COPIABLES.contains(c.tipo())) {
                JsonNode v = f.get(n);
                if (v != null && !v.isNull() && !(v.isTextual() && v.asText().isEmpty())) {
                    campos.put(n, v.isNumber() ? v.decimalValue() : v.isBoolean() ? v.booleanValue() : v.asText());
                }
            } else if ("personOrGroup".equals(c.tipo())) {
                ponerPersonas(personas, n, f);
            } else {
                omitidas.add(n);
            }
        }
        if (!omitidas.isEmpty()) {
            log.info("Saldo {}: columnas no copiadas por su tipo: {}", codigoSaldo, omitidas);
        }
        campos.put("C_x00f3_digoAnticipo", codigoSaldo);
        campos.put("Importe", saldo);
        campos.put("Estado", "Pendiente");
        campos.put("factura_subida", false);
        campos.put("Status_aprob", "Approved");
        campos.put("Observaciones", "Saldo de " + codigoOriginal + " (" + LocalDia.hoy() + ")");

        long saldoId = listClient.crearAnticipo(campos);
        if (!personas.isEmpty()) {
            listClient.actualizarAnticipo(saldoId, personas);
        }
        copiarConstancias(original.getSpId(), saldoId, codigoSaldo);
        return saldoId;
    }

    /** Persona de una o varias: Graph la devuelve como {@code XLookupId} o como lista de objetos. */
    private static void ponerPersonas(Map<String, Object> destino, String nombre, JsonNode f) {
        List<Integer> ids = new ArrayList<>();
        boolean varias = false;
        JsonNode lookup = f.get(nombre + "LookupId");
        JsonNode valor = f.get(nombre);
        if (lookup != null && !lookup.isNull()) {
            if (lookup.isArray()) {
                varias = true;
                lookup.forEach(x -> ids.add(x.asInt()));
            } else if (lookup.asInt(0) > 0) {
                ids.add(lookup.asInt());
            }
        } else if (valor != null && valor.isArray()) {
            varias = true;
            valor.forEach(x -> {
                int id = x.path("LookupId").asInt(0);
                if (id > 0) {
                    ids.add(id);
                }
            });
        } else if (valor != null && valor.isObject() && valor.path("LookupId").asInt(0) > 0) {
            ids.add(valor.path("LookupId").asInt());
        }
        if (ids.isEmpty()) {
            return;
        }
        if (varias) {
            destino.put(nombre + "LookupId@odata.type", "Collection(Edm.Int32)");
            destino.put(nombre + "LookupId", ids);
        } else {
            destino.put(nombre + "LookupId", ids.get(0));
        }
    }

    /** Las constancias de pago del original se copian al saldo: el pago es el mismo. */
    private void copiarConstancias(long originalId, long saldoId, String codigoSaldo) {
        record Constancia(String nombre, String ruta, byte[] contenido) {
        }
        List<Constancia> constancias = jdbc.sql("""
                        SELECT nombre, ruta_servidor, contenido FROM documento
                        WHERE anticipo_sp_id = :id AND tipo = 'CONSTANCIA' AND activo AND origen = 'SHAREPOINT'
                        """)
                .param("id", originalId)
                .query((rs, n) -> new Constancia(rs.getString("nombre"), rs.getString("ruta_servidor"),
                        rs.getBytes("contenido")))
                .list();
        for (Constancia c : constancias) {
            try {
                byte[] bytes = c.contenido() != null ? c.contenido() : sharePointRest.descargarAdjunto(c.ruta());
                sharePointRest.adjuntar(saldoId, c.nombre(), bytes);
            } catch (Exception e) {
                log.warn("Saldo {}: no se pudo copiar la constancia {}: {}", codigoSaldo, c.nombre(), e.getMessage());
            }
        }
    }

    private void ajustarOriginal(Anticipo original, BigDecimal parte, String codigo) {
        Map<String, Object> cambios = new LinkedHashMap<>();
        cambios.put("Importe", parte);
        cambios.put("C_x00f3_digoAnticipo", codigo);
        listClient.actualizarAnticipo(original.getSpId(), cambios);
        original.setImporte(parte);
        original.setCodigoAnticipo(codigo);
        anticipos.save(original);
    }

    private Optional<String> raizDe(long spId) {
        return jdbc.sql("""
                        SELECT raiz_codigo FROM particion
                        WHERE saldo_sp_id = :id OR original_sp_id = :id
                        ORDER BY id LIMIT 1
                        """)
                .param("id", spId).query(String.class).optional();
    }

    /** El mayor sufijo usado ya en la raiz, en originales y saldos. */
    private int ultimoNumero(String raiz) {
        int max = 0;
        for (String c : jdbc.sql("""
                        SELECT codigo_original_despues FROM particion WHERE raiz_codigo = :raiz
                        UNION ALL SELECT codigo_saldo FROM particion WHERE raiz_codigo = :raiz
                        """)
                .param("raiz", raiz).query(String.class).list()) {
            max = Math.max(max, numero(c));
        }
        return max;
    }

    private static int numero(String codigo) {
        if (codigo == null) {
            return 0;
        }
        Matcher m = SUFIJO.matcher(codigo);
        return m.find() ? Integer.parseInt(m.group(1)) : 0;
    }

    private void anotar(long id, String estado, Long saldoId, String error) {
        aparte.executeWithoutResult(s -> jdbc.sql("""
                        UPDATE particion SET estado = :estado, saldo_sp_id = COALESCE(:saldo, saldo_sp_id), error = :error
                        WHERE id = :id
                        """)
                .param("estado", estado).param("saldo", saldoId, java.sql.Types.BIGINT)
                .param("error", error, java.sql.Types.VARCHAR).param("id", id).update());
    }

    private void anotarError(long id, String error) {
        aparte.executeWithoutResult(s -> jdbc.sql("UPDATE particion SET error = :error WHERE id = :id")
                .param("error", error == null ? "error sin mensaje" : error.length() > 500 ? error.substring(0, 500) : error)
                .param("id", id).update());
    }

    /** Fecha de hoy en Lima, para la nota del saldo. */
    private static final class LocalDia {
        static String hoy() {
            return java.time.LocalDate.now(ZoneId.of("America/Lima")).format(DIA);
        }
    }
}
