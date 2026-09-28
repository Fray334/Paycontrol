package com.dpworld.paycontrol.service;

import com.dpworld.paycontrol.config.PaycontrolProperties;
import com.dpworld.paycontrol.domain.SitioSharePoint;
import com.dpworld.paycontrol.domain.SpUser;
import com.dpworld.paycontrol.graph.GraphException;
import com.dpworld.paycontrol.graph.SharePointListClient;
import com.dpworld.paycontrol.graph.SharePointRestClient;
import com.dpworld.paycontrol.repo.SpUserRepository;
import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Sincronizacion del espejo local con SharePoint a traves de Microsoft Graph.
 *
 * <p>Sustituye a la carga desde CSV como fuente autorizada. Graph devuelve los datos con
 * mucha mas fidelidad que el export:
 * <ul>
 *   <li>nombres internos de columna, no las etiquetas traducidas;</li>
 *   <li>fechas en ISO 8601 con zona, en lugar de texto en el formato del sitio;</li>
 *   <li>columnas de tipo persona como {@code ...LookupId}, que cruzadas con los usuarios del
 *       sitio dan el <b>correo real</b>. El CSV solo conserva el nombre para mostrar, y eso
 *       es lo que impedia completar el correo de los ejecutivos.</li>
 * </ul>
 *
 * <p>Sobre la direccion de la escritura: no se escribe en paralelo a SharePoint y Postgres.
 * Escribir en dos sitios a la vez abre la puerta a que uno tenga exito y el otro falle,
 * dejando ambos sistemas discrepando sin que nadie se entere. El orden es siempre: primero
 * SharePoint, que es la fuente de verdad, y despues el espejo. Esta clase cubre el otro
 * sentido, el de los cambios que hace la Power App de aprobacion, sobre la que no tenemos
 * control: se traen con consultas incrementales.
 */
@Service
public class SincronizacionService {

    private static final Logger log = LoggerFactory.getLogger(SincronizacionService.class);

    private static final String CLAVE_ANTICIPOS = "ANTICIPOS";
    private static final String CLAVE_CUENTAS = "CUENTAS";

    // Nombres internos REALES de LISTA DE CUENTAS BANCARIAS, obtenidos de
    // GET /sites/{id}/lists/{id}/columns. No coinciden con las etiquetas que muestra el
    // export a CSV: las cuatro primeras columnas se crearon sin nombre propio y SharePoint
    // las bautizo field_1..field_4. Usar la etiqueta visible devuelve siempre null.
    private static final String CUENTAS_BENEFICIARIO = "Title";        // titulo
    private static final String CUENTAS_RUC = "field_1";               // Ruc Beneficiario
    private static final String CUENTAS_MONEDA = "field_2";            // moneda
    private static final String CUENTAS_CUENTA = "field_3";            // Cuenta Bancaria Registrada
    private static final String CUENTAS_EJECUTIVO = "field_4";         // Ejecutivos
    private static final String CUENTAS_AREA = "dry_x002d_reefer";
    private static final String CUENTAS_APROBADOR = "Aprobador_claimsLookupId";

    private final SharePointListClient listClient;
    private final SharePointRestClient restClient;
    private final SpUserRepository spUsers;
    private final JdbcClient jdbc;
    private final PaycontrolProperties props;
    private final IdentidadService identidad;
    private final ExpedienteService expedientes;

    private final EnvioDirectoService envioDirecto;

    public SincronizacionService(SharePointListClient listClient,
                                 SharePointRestClient restClient,
                                 SpUserRepository spUsers,
                                 JdbcClient jdbc,
                                 PaycontrolProperties props,
                                 IdentidadService identidad,
                                 ExpedienteService expedientes,
                                 EnvioDirectoService envioDirecto) {
        this.envioDirecto = envioDirecto;
        this.identidad = identidad;
        this.expedientes = expedientes;
        this.listClient = listClient;
        this.restClient = restClient;
        this.spUsers = spUsers;
        this.jdbc = jdbc;
        this.props = props;
    }

    public record Resultado(String operacion, int procesados, int actualizados, String detalle) {
    }

    /**
     * Estado de cada sincronizacion, para que el panel pueda decir cuando fue la ultima vez y
     * si quedo algo pendiente. No se expone el enlace de delta, solo si existe: es una URL
     * firmada de Graph y no aporta nada a quien mira la pantalla.
     *
     * <p>Se distingue lo que hay ahora ({@code contenido}) de cuanto se ha procesado desde
     * siempre ({@code procesadosAcumulado}). Son cifras muy distintas —el contador suma cada
     * pasada— y presentarlas como una sola hace pensar que el espejo tiene decenas de miles
     * de registros cuando tiene unos pocos miles.
     */
    public List<Map<String, Object>> estado() {
        long anticipos = contar("SELECT COUNT(*) FROM anticipo");
        long beneficiarios = contar("SELECT COUNT(*) FROM beneficiario WHERE activo");
        long ejecutivos = contar("SELECT COUNT(*) FROM ejecutivo WHERE activo");

        return jdbc.sql("""
                        SELECT clave, ultima_ejecucion, elementos_procesados, ultimo_error,
                               (delta_link IS NOT NULL AND delta_link <> '') AS tiene_delta
                        FROM sync_state ORDER BY clave
                        """)
                .query((rs, n) -> {
                    String clave = rs.getString("clave");
                    boolean esAnticipos = CLAVE_ANTICIPOS.equals(clave);

                    Map<String, Object> fila = new LinkedHashMap<>();
                    fila.put("clave", clave);
                    Timestamp ts = rs.getTimestamp("ultima_ejecucion");
                    fila.put("ultimaEjecucion", ts == null ? null : ts.toInstant().toString());
                    fila.put("procesadosAcumulado", rs.getLong("elementos_procesados"));
                    fila.put("contenido", esAnticipos
                            ? anticipos + " anticipos"
                            : beneficiarios + " beneficiarios · " + ejecutivos + " ejecutivos");
                    // Desde el 2026-09-15 las dos listas usan consulta incremental.
                    fila.put("usaDelta", true);
                    fila.put("tieneDelta", rs.getBoolean("tiene_delta"));
                    fila.put("ultimoError", rs.getString("ultimo_error"));
                    return fila;
                })
                .list();
    }

    private long contar(String sql) {
        Long valor = jdbc.sql(sql).query(Long.class).optional().orElse(0L);
        return valor == null ? 0L : valor;
    }

    // ---------------------------------------------------------------------------------
    // 1. Usuarios del sitio
    // ---------------------------------------------------------------------------------

    /**
     * Cachea la correspondencia entre identificador interno y correo para ambos sitios.
     * Es requisito de todo lo demas: sin ella los campos de persona son numeros sueltos.
     *
     * <p>Cada fila queda marcada con el sitio que emitio el numero. Cuando la clave era solo
     * el correo, el segundo sitio pisaba al primero y la cache devolvia, para una persona
     * correcta, el numero que en la lista de anticipos pertenece a otra.
     */
    @Transactional
    public Resultado sincronizarUsuarios() {
        Map<SitioSharePoint, String> sitios = new LinkedHashMap<>();
        sitios.put(SitioSharePoint.ANTICIPOS, props.graph().sites().anticiposWebUrl());
        sitios.put(SitioSharePoint.CUENTAS, props.graph().sites().cuentasWebUrl());

        int total = 0;
        for (Map.Entry<SitioSharePoint, String> entrada : sitios.entrySet()) {
            String webUrl = entrada.getValue();
            if (webUrl == null || webUrl.isBlank()) {
                continue;
            }
            for (SharePointRestClient.UsuarioSitio u : restClient.listarUsuariosDelSitio(webUrl)) {
                spUsers.save(new SpUser(entrada.getKey(), u.email(), u.id(), u.nombre()));
                total++;
            }
        }
        log.info("Sincronizados {} usuarios de sitio", total);
        return new Resultado("usuarios", total, total, null);
    }

    // ---------------------------------------------------------------------------------
    // 2. Correo de los ejecutivos
    // ---------------------------------------------------------------------------------

    /**
     * Completa {@code ejecutivo.email} cruzando la columna de persona Aprobador_claims de la
     * lista de cuentas con los usuarios del sitio.
     *
     * <p>Este es el dato que el CSV no puede aportar, y sin el la cadena de aprobacion se
     * genera sin responsable. Derivarlo del historico tampoco sirve: una misma persona
     * registra a nombre de varios ejecutivos, asi que el correo mas frecuente para un nombre
     * no es necesariamente el suyo.
     */
    @Transactional
    public Resultado sincronizarEjecutivos() {
        Map<Integer, String> porLookupId = new HashMap<>();
        for (SharePointRestClient.UsuarioSitio u
                : restClient.listarUsuariosDelSitio(props.graph().sites().cuentasWebUrl())) {
            porLookupId.put(u.id(), u.email());
        }

        int procesados = 0;
        int correosAsignados = 0;
        int beneficiarios = 0;
        int valores = 0;
        String siguiente = null;
        Set<String> vistos = new HashSet<>();
        Set<String> titulosVistos = new HashSet<>();
        Map<String, Integer> vecesPorTitulo = new LinkedHashMap<>();
        Map<String, Set<String>> valoresVistos = new HashMap<>();

        do {
            SharePointListClient.Pagina pagina =
                    listClient.listarCuentas(props.sync().tamanoPagina(), siguiente);

            for (JsonNode item : pagina.elementos()) {
                JsonNode campos = item.path("fields");
                procesados++;

                // --- Ejecutivo: nombre desde una columna de opciones, correo desde la de persona
                String nombre = texto(campos, CUENTAS_EJECUTIVO);
                String areaClave = texto(campos, CUENTAS_AREA);
                if (nombre != null && areaClave != null) {
                    Integer lookupId = entero(campos, CUENTAS_APROBADOR);
                    String email = lookupId == null ? null : porLookupId.get(lookupId);
                    String area = areaClave.toUpperCase(Locale.ROOT);

                    // Se reactiva al volver a aparecer: quien regresa a la lista vuelve a ser
                    // elegible sin que nadie tenga que tocar la base de datos.
                    jdbc.sql("""
                                    INSERT INTO ejecutivo (nombre, email, area_clave, activo)
                                    VALUES (:nombre, :email, :area, TRUE)
                                    ON CONFLICT (LOWER(TRIM(nombre)), area_clave) DO UPDATE SET
                                        email = COALESCE(EXCLUDED.email, ejecutivo.email),
                                        activo = TRUE,
                                        actualizado_en = NOW()
                                    """)
                            .param("nombre", nombre)
                            .param("email", email)
                            .param("area", area)
                            .update();
                    vistos.add(clave(nombre, area));
                    if (email != null) {
                        correosAsignados++;
                    }
                }

                // --- Beneficiario: bloque coherente por fila
                String titulo = texto(campos, CUENTAS_BENEFICIARIO);
                if (titulo != null) {
                    vecesPorTitulo.merge(titulo.trim(), 1, Integer::sum);
                    titulosVistos.add(titulo.trim().toLowerCase(Locale.ROOT));
                    jdbc.sql("""
                                    INSERT INTO beneficiario (titulo, ruc, cuenta_bancaria, moneda, activo)
                                    VALUES (:titulo, :ruc, :cuenta, :moneda, TRUE)
                                    ON CONFLICT (LOWER(TRIM(titulo))) DO UPDATE SET
                                        ruc = COALESCE(EXCLUDED.ruc, beneficiario.ruc),
                                        cuenta_bancaria = COALESCE(EXCLUDED.cuenta_bancaria,
                                                                   beneficiario.cuenta_bancaria),
                                        moneda = COALESCE(EXCLUDED.moneda, beneficiario.moneda),
                                        activo = TRUE,
                                        actualizado_en = NOW()
                                    """)
                            .param("titulo", titulo)
                            .param("ruc", texto(campos, CUENTAS_RUC))
                            .param("cuenta", texto(campos, CUENTAS_CUENTA))
                            .param("moneda", texto(campos, CUENTAS_MONEDA))
                            .update();
                    beneficiarios++;
                }

                // --- Catalogos sueltos: cada columna es independiente de las demas
                valores += insertarValor("CLIENTE", texto(campos, "Cliente_4"), valoresVistos);
                valores += insertarValor("LINEA_BUDGET", texto(campos, "Linea_budget"), valoresVistos);
                valores += insertarValor("PROVEEDOR_TRANSPORTE", texto(campos, "Proveedor_transporte"), valoresVistos);
                valores += insertarValor("CLIENTE_ARRUMAJE", texto(campos, "Clientes_arrumaje"), valoresVistos);
            }
            siguiente = pagina.siguienteEnlace();
        } while (siguiente != null && !siguiente.isBlank());

        int desactivados = desactivarEjecutivosAusentes(vistos);
        int beneficiariosRetirados = desactivarBeneficiariosAusentes(titulosVistos);
        int valoresRetirados = desactivarValoresAusentes(valoresVistos);

        Long sinCorreo = jdbc.sql("SELECT COUNT(*) FROM ejecutivo WHERE activo AND email IS NULL")
                .query(Long.class).single();

        // Se informa de cuantos quedaron, no solo de cuantas filas se leyeron. La lista de
        // origen repite titulos y la clave unica los funde, asi que las dos cifras difieren y
        // ver solo la primera hace pensar que se perdieron registros.
        Long beneficiariosDistintos = jdbc.sql("SELECT COUNT(*) FROM beneficiario WHERE activo")
                .query(Long.class).single();
        avisarDeTitulosRepetidos(vecesPorTitulo);

        marcarSync(CLAVE_CUENTAS, null, procesados);

        // Los ejecutivos nuevos no pueden rendir lo suyo hasta que se resuelve su alias de
        // identidad, asi que se recalcula aqui, justo despues de que aparezcan.
        IdentidadService.ResultadoResolucion alias = identidad.resolverAlias();

        String detalle = String.format(
                "%d filas con beneficiario -> %d beneficiarios activos (%d retirados), "
                        + "%d valores de catalogo nuevos o reactivados (%d retirados), %d correos asignados, "
                        + "%d ejecutivos desactivados, "
                        + "%d activos sin correo, alias: %d por directorio / %d por historico / "
                        + "%d sin verificar / %d huerfanos retirados",
                beneficiarios, beneficiariosDistintos, beneficiariosRetirados, valores, valoresRetirados,
                correosAsignados, desactivados, sinCorreo,
                alias.porGraph(), alias.porHistorico(), alias.sinVerificar(), alias.retirados());
        log.info("Catalogos sincronizados desde Graph: {} filas procesadas. {}", procesados, detalle);
        return new Resultado("ejecutivos", procesados, correosAsignados, detalle);
    }

    /**
     * Reconoce la respuesta con la que Graph dice que hay que empezar de nuevo.
     *
     * <p>Se comprueba tambien el texto porque el codigo por si solo es ambiguo: un 404 puede
     * ser tanto un enlace caducado como una lista que se borro, y el marcador
     * {@code resyncRequired} es lo unico que lo distingue sin lugar a dudas.
     */
    private static boolean esDeltaCaducado(GraphException e) {
        if (e.statusCode() == 410) {
            return true;
        }
        String mensaje = e.getMessage() == null ? "" : e.getMessage();
        return (e.statusCode() == 400 || e.statusCode() == 404)
                && mensaje.toLowerCase(Locale.ROOT).contains("resync");
    }

    /**
     * Desactiva a los ejecutivos que ya no figuran en la lista de cuentas.
     *
     * <p>Se desactiva en lugar de borrar: el nombre del ejecutivo esta escrito en miles de
     * anticipos historicos y la fila sigue haciendo falta para leerlos. Desactivado significa
     * que deja de ofrecerse al registrar y deja de resolverse como aprobador, que es lo que
     * corresponde a alguien cesado.
     *
     * <p>Como en el espejo de anticipos, no se toca nada si la pasada no vio a nadie: seria
     * indistinguible de un fallo de lectura y dejaria el catalogo entero inutilizable.
     */
    private int desactivarEjecutivosAusentes(Set<String> vistos) {
        if (vistos.isEmpty()) {
            log.warn("La lista de cuentas no devolvio ningun ejecutivo; no se desactiva a nadie");
            return 0;
        }

        // Las claves se vinculan como parametros y no concatenadas en una cadena: un nombre
        // con una coma dentro romperia cualquier separador que eligieramos.
        int desactivados = jdbc.sql("""
                        UPDATE ejecutivo SET activo = FALSE, actualizado_en = NOW()
                        WHERE activo
                          AND (LOWER(TRIM(nombre)) || '|' || area_clave) NOT IN (:claves)
                        """)
                .param("claves", vistos)
                .update();

        if (desactivados > 0) {
            log.info("Desactivados {} ejecutivos: ya no figuran en la lista de cuentas", desactivados);
        }
        return desactivados;
    }

    /**
     * Desactiva los beneficiarios que ya no figuran en la lista de cuentas.
     *
     * <p>Desactivar y no borrar, por la misma razon que con los ejecutivos: el titulo esta
     * escrito en miles de anticipos historicos. Un beneficiario inactivo deja de ofrecerse al
     * registrar, que es lo que se busca cuando se retira una empresa del listado.
     */
    private int desactivarBeneficiariosAusentes(Set<String> titulosVistos) {
        if (titulosVistos.isEmpty()) {
            log.warn("La lista de cuentas no devolvio ningun beneficiario; no se desactiva ninguno");
            return 0;
        }

        int retirados = jdbc.sql("""
                        UPDATE beneficiario SET activo = FALSE, actualizado_en = NOW()
                        WHERE activo AND LOWER(TRIM(titulo)) NOT IN (:titulos)
                        """)
                .param("titulos", titulosVistos)
                .update();

        if (retirados > 0) {
            log.info("Desactivados {} beneficiarios: ya no figuran en la lista de cuentas", retirados);
        }
        return retirados;
    }

    /**
     * Retira de los catalogos sueltos (clientes, lineas de budget...) lo que ya no esta en la
     * lista de cuentas. Por tipo y con la misma salvaguarda que los beneficiarios: si una pasada no
     * vio ningun valor de un tipo, no se toca ese tipo, porque es mas probable un fallo de lectura
     * que una columna vaciada.
     */
    private int desactivarValoresAusentes(Map<String, Set<String>> vistos) {
        int retirados = 0;
        for (String tipo : List.of("CLIENTE", "LINEA_BUDGET", "PROVEEDOR_TRANSPORTE", "CLIENTE_ARRUMAJE")) {
            Set<String> delTipo = vistos.getOrDefault(tipo, Set.of());
            if (delTipo.isEmpty()) {
                log.warn("La lista de cuentas no devolvio valores de {}; no se retira ninguno", tipo);
                continue;
            }
            int n = jdbc.sql("""
                            UPDATE catalogo_valor SET activo = FALSE, actualizado_en = NOW()
                            WHERE tipo = :tipo AND activo AND LOWER(TRIM(valor)) NOT IN (:valores)
                            """)
                    .param("tipo", tipo)
                    .param("valores", delTipo)
                    .update();
            if (n > 0) {
                log.info("Retirados {} valores de {}: ya no figuran en la lista de cuentas", n, tipo);
            }
            retirados += n;
        }
        return retirados;
    }

    /** Lo que respondio SharePoint al preguntarle si la lista de cuentas cambio. */
    public record CambiosEnCuentas(boolean hayCambios, int elementos, String deltaLink) {
    }

    /**
     * Pregunta a SharePoint si LISTA DE CUENTAS BANCARIAS cambio desde la ultima pasada, como hace
     * "Traer cambios" con los anticipos. Cuesta una llamada cuando no hay nada nuevo; releer la
     * lista entera y resolver los alias costaba unos 17 s cada vez.
     *
     * <p>Si algo cambio se relee la lista completa ({@link #sincronizarEjecutivos()}) en vez de
     * aplicar solo los elementos cambiados: una fila guarda valores de catalogos independientes
     * (un beneficiario y un cliente que no tienen nada que ver) y retirar lo que ya no esta exige
     * ver la lista entera. El enlace nuevo solo se guarda con {@link #confirmarDeltaCuentas} cuando
     * esa relectura termina bien; si falla, la proxima pasada lo vuelve a intentar.
     */
    public CambiosEnCuentas revisarCambiosEnCuentas() {
        String deltaLink = jdbc.sql("SELECT delta_link FROM sync_state WHERE clave = :c")
                .param("c", CLAVE_CUENTAS)
                .query(String.class)
                .optional()
                .orElse(null);

        SharePointListClient.Delta delta;
        try {
            delta = listClient.deltaCuentas(deltaLink);
        } catch (GraphException e) {
            if (!esDeltaCaducado(e) || deltaLink == null) {
                throw e;
            }
            log.warn("El enlace incremental de la lista de cuentas ya no vale ({}); se empieza de nuevo", e.statusCode());
            deltaLink = null;
            delta = listClient.deltaCuentas(null);
        }
        boolean sinPuntoDePartida = deltaLink == null || deltaLink.isBlank();
        return new CambiosEnCuentas(sinPuntoDePartida || !delta.elementos().isEmpty(),
                delta.elementos().size(), delta.deltaLink());
    }

    public void confirmarDeltaCuentas(String deltaLink) {
        marcarSync(CLAVE_CUENTAS, deltaLink, 0);
    }

    /** Misma forma que la clave unica de la tabla, para poder compararlas en SQL. */
    private static String clave(String nombre, String area) {
        return nombre.trim().toLowerCase(Locale.ROOT) + "|" + area;
    }

    /**
     * Avisa de los beneficiarios que la lista de origen trae mas de una vez.
     *
     * <p>Los repetidos hay que contarlos aqui, mientras se recorre el origen: el espejo tiene
     * indice unico sobre el titulo, asi que buscarlos en el nunca encontraria ninguno.
     *
     * <p>No es solo ruido: dos filas con igual titulo pueden traer RUC o cuenta bancaria
     * distintos, y al fundirlas prevalece la ultima leida. La Power App tenia el mismo
     * problema en peor forma —su LookUp se quedaba con la primera coincidencia y podia
     * devolver la cuenta de otro—, pero conviene limpiarlo en el origen, no taparlo aqui.
     */
    private void avisarDeTitulosRepetidos(Map<String, Integer> vecesPorTitulo) {
        List<Map.Entry<String, Integer>> repetidos = vecesPorTitulo.entrySet().stream()
                .filter(e -> e.getValue() > 1)
                .sorted((a, b) -> Integer.compare(b.getValue(), a.getValue()))
                .toList();

        if (repetidos.isEmpty()) {
            return;
        }
        log.warn("La lista de cuentas repite {} beneficiario(s); se conserva un registro por "
                + "titulo y prevalece el ultimo leido. Conviene revisarlos en el origen:",
                repetidos.size());
        repetidos.stream().limit(20).forEach(e -> log.warn("   {} (x{})", e.getKey(), e.getValue()));
    }

    private int insertarValor(String tipo, String valor, Map<String, Set<String>> vistos) {
        if (valor == null || valor.isBlank()) {
            return 0;
        }
        vistos.computeIfAbsent(tipo, t -> new HashSet<>()).add(valor.trim().toLowerCase(Locale.ROOT));
        // Un valor que vuelve a la lista se reactiva. Antes era DO NOTHING y, como ademas nunca se
        // retiraba nada, un cliente borrado en SharePoint se seguia ofreciendo en el formulario.
        return jdbc.sql("""
                        INSERT INTO catalogo_valor (tipo, valor) VALUES (:tipo, :valor)
                        ON CONFLICT (tipo, LOWER(TRIM(valor))) DO UPDATE
                            SET activo = TRUE, actualizado_en = NOW()
                            WHERE NOT catalogo_valor.activo
                        """)
                .param("tipo", tipo)
                .param("valor", valor)
                .update();
    }

    // ---------------------------------------------------------------------------------
    // 3. Anticipos
    // ---------------------------------------------------------------------------------

    /**
     * Recarga completa y reconciliacion contra SharePoint.
     *
     * <p>Ademas de insertar y actualizar, <strong>retira del espejo lo que ya no existe en el
     * origen</strong>. Esto no es un extra: la consulta incremental solo informa de una baja
     * si ya habia un punto de partida establecido, de modo que un elemento borrado antes de
     * la primera pasada nunca llegaria a notificarse y se quedaria en el espejo para siempre.
     * Un anticipo fantasma no es inocuo, porque la regla de rendicion lo cuenta como
     * pendiente y bloquea al usuario por una deuda que ya no existe.
     */
    @Transactional
    public Resultado backfillAnticipos() {
        int procesados = 0;
        String siguiente = null;
        Set<Long> vistos = new HashSet<>();

        do {
            SharePointListClient.Pagina pagina =
                    listClient.listarAnticipos(null, props.sync().tamanoPagina(), siguiente);
            for (JsonNode item : pagina.elementos()) {
                Long spId = idDe(item);
                if (spId != null) {
                    vistos.add(spId);
                }
                if (upsert(item)) {
                    procesados++;
                }
            }
            siguiente = pagina.siguienteEnlace();
            if (procesados % 500 == 0 && procesados > 0) {
                log.info("Backfill: {} anticipos procesados...", procesados);
            }
        } while (siguiente != null && !siguiente.isBlank());

        int retirados = podarAusentes(vistos);

        marcarSync(CLAVE_ANTICIPOS, null, procesados);
        int sembrados = expedientes.sembrarDesdeEspejo();
        expedientes.alinearConSharePoint();
        envioDirecto.enviarLosListos();
        log.info("Backfill completo: {} anticipos, {} retirados del espejo", procesados, retirados);

        List<String> notas = new ArrayList<>();
        if (retirados > 0) {
            notas.add(retirados + " anticipos retirados por no existir ya en SharePoint");
        }
        if (sembrados > 0) {
            notas.add(sembrados + " expedientes creados desde el histórico");
        }
        return new Resultado("backfill", procesados, procesados,
                notas.isEmpty() ? null : String.join("; ", notas));
    }

    /**
     * Borra las filas del espejo cuyo id no aparecio en la pasada completa.
     *
     * <p>Se exige haber visto algo antes de borrar nada. Una pasada que no devuelve ni un
     * elemento es muchisimo mas probable que sea un fallo de permisos o de red que una lista
     * realmente vacia, y confiar en ella vaciaria el espejo entero.
     */
    private int podarAusentes(Set<Long> vistos) {
        if (vistos.isEmpty()) {
            log.warn("La pasada completa no devolvio ningun anticipo; no se retira nada del espejo");
            return 0;
        }

        String ids = vistos.stream().map(String::valueOf).collect(Collectors.joining(","));
        // Los ausentes que estan en el historico se archivan; solo se borran los que no.
        int archivados = jdbc.sql("""
                        UPDATE anticipo a
                        SET archivado_en = COALESCE(a.archivado_en, NOW()),
                            historico_sp_id = COALESCE(a.historico_sp_id, m.historico_sp_id)
                        FROM migracion_item m
                        WHERE m.origen_sp_id = a.sp_id AND m.estado IN ('COMPLETO', 'DESFASE')
                          AND m.historico_sp_id IS NOT NULL
                          AND a.sp_id <> ALL (string_to_array(:ids, ',')::bigint[])
                          AND a.archivado_en IS NULL
                        """)
                .param("ids", ids)
                .update();
        if (archivados > 0) {
            log.info("Archivados {} anticipos que ya solo estan en el historico", archivados);
        }
        int retirados = jdbc.sql("""
                        DELETE FROM anticipo
                        WHERE sp_id <> ALL (string_to_array(:ids, ',')::bigint[]) AND archivado_en IS NULL
                        """)
                .param("ids", ids)
                .update();

        if (retirados > 0) {
            log.info("Retirados {} anticipos del espejo: ya no existen en SharePoint", retirados);
        }
        return retirados;
    }

    private static Long idDe(JsonNode item) {
        JsonNode campos = item.path("fields");
        JsonNode id = campos.hasNonNull("id") ? campos.get("id") : item.path("id");
        if (id.isMissingNode() || id.isNull()) {
            return null;
        }
        try {
            return Long.valueOf(id.asText().trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * Trae solo lo que cambio desde la ultima pasada. Es el mecanismo que mantiene alineado
     * el espejo con las decisiones que toma la Power App de aprobacion.
     */
    @Transactional
    public Resultado sincronizarIncremental() {
        String deltaLink = jdbc.sql("SELECT delta_link FROM sync_state WHERE clave = :c")
                .param("c", CLAVE_ANTICIPOS)
                .query(String.class)
                .optional()
                .orElse(null);

        SharePointListClient.Delta delta;
        try {
            delta = listClient.deltaAnticipos(deltaLink);
        } catch (GraphException e) {
            if (!esDeltaCaducado(e) || deltaLink == null) {
                throw e;
            }
            // Graph invalida el enlace pasado un tiempo o si la lista cambia de estructura.
            // Reanudar con uno nuevo crearia un punto de partida limpio, y las bajas ocurridas
            // en el hueco no se anunciarian jamas: hace falta una pasada completa que ademas
            // reconcilie. Insistir con el enlace viejo dejaria la sincronizacion muerta.
            log.warn("El enlace de consulta incremental ya no vale ({}); se recurre a una pasada completa",
                    e.statusCode());
            return backfillAnticipos();
        }

        int actualizados = 0;
        for (JsonNode item : delta.elementos()) {
            if (upsert(item)) {
                actualizados++;
            }
        }

        marcarSync(CLAVE_ANTICIPOS, delta.deltaLink(), actualizados);

        // Un anticipo que llega ya "Enviado a costos" —lo normal cuando la rendicion se hizo
        // desde la Power App— necesita su expediente o Costos no lo vera nunca.
        int sembrados = expedientes.sembrarDesdeEspejo();
        // Y uno que ya lo tenia debe seguir a SharePoint si alli lo cerraron o lo devolvieron.
        int alineados = expedientes.alinearConSharePoint();
        // Los anticipos directos van a Costos cuando llega el PDF, que acaba de llegar aqui.
        envioDirecto.enviarLosListos();

        if (actualizados > 0) {
            log.info("Sincronizacion incremental: {} anticipos actualizados", actualizados);
        }
        String nota = sembrados > 0 || alineados > 0
                ? sembrados + " expedientes creados, " + alineados + " alineados con SharePoint"
                : null;
        return new Resultado("incremental", delta.elementos().size(), actualizados, nota);
    }

    /**
     * Inserta o actualiza un elemento en el espejo.
     *
     * <p>Se refrescan todas las columnas que vienen de SharePoint, tambien los datos de la
     * solicitud (BL, beneficiario, importe...). Hasta el 2026-09-14 esos se conservaban tal como
     * se registraron, y una correccion hecha a mano en la lista no llegaba nunca a PayControl:
     * el historial, las bandejas y la rendicion trabajaban con el dato viejo. Decidido con la
     * usuaria: el espejo debe ser fiel a SharePoint.
     */
    private static String iterarNombres(JsonNode item) {
        List<String> nombres = new ArrayList<>();
        item.fieldNames().forEachRemaining(nombres::add);
        return String.join(", ", nombres);
    }

    /**
     * Trae de SharePoint un solo anticipo y lo deja en el espejo. Para lo que PayControl acaba de
     * crear o cambiar y tiene que verse ya, sin esperar a la siguiente pasada (el saldo de una
     * particion, por ejemplo).
     */
    public void refrescarAnticipo(long spId) {
        upsert(listClient.obtenerElemento(props.graph().lists().anticipos(), spId));
    }

    private boolean upsert(JsonNode item) {
        JsonNode campos = item.path("fields");
        if (campos.isMissingNode() || !campos.hasNonNull("id")) {
            // Los elementos borrados llegan con @removed y sin campos.
            // Graph marca las bajas de DOS formas segun el recurso: `@removed` en las unidades
            // de OneDrive y la faceta `deleted` en los elementos de lista de SharePoint, que es
            // la que llega aqui. Mirar solo la primera hacia que ninguna baja se procesara nunca:
            // el anticipo seguia en el espejo, la pantalla ofrecia acciones sobre el, y
            // SharePoint las rechazaba con "Item does not exist".
            if ((item.has("@removed") || item.has("deleted")) && item.hasNonNull("id")) {
                long id = Long.parseLong(item.get("id").asText());
                // Lo que ya esta copiado en el historico no se borra del espejo: se archiva, y sigue
                // visible en PayControl con su expediente y sus documentos (fase 7).
                int archivados = jdbc.sql("""
                                UPDATE anticipo
                                SET archivado_en = COALESCE(archivado_en, NOW()),
                                    historico_sp_id = COALESCE(historico_sp_id,
                                        (SELECT m.historico_sp_id FROM migracion_item m
                                         WHERE m.origen_sp_id = :id AND m.estado IN ('COMPLETO', 'DESFASE')))
                                WHERE sp_id = :id
                                  AND (historico_sp_id IS NOT NULL OR EXISTS (
                                       SELECT 1 FROM migracion_item m
                                       WHERE m.origen_sp_id = :id AND m.estado IN ('COMPLETO', 'DESFASE')
                                         AND m.historico_sp_id IS NOT NULL))
                                """)
                        .param("id", id).update();
                if (archivados > 0) {
                    log.info("Anticipo {} ya no esta en la lista de trabajo; queda archivado (esta en el historico)", id);
                    return true;
                }
                jdbc.sql("DELETE FROM anticipo WHERE sp_id = :id").param("id", id).update();
                jdbc.sql("DELETE FROM expediente WHERE anticipo_sp_id = :id").param("id", id).update();
                log.info("Anticipo {} eliminado en SharePoint; se retira del espejo", id);
                return true;
            }
            log.warn("Elemento del delta sin campos y sin marca de baja; claves: {}",
                    iterarNombres(item));
            return false;
        }

        long spId = Long.parseLong(campos.get("id").asText());

        jdbc.sql("""
                        INSERT INTO anticipo (
                            sp_id, titulo, email_usuario, fecha, solicitante, concepto,
                            razon_social, ruc_beneficiario, moneda, importe, cuenta_corriente,
                            tipo_operacion, referencia_bl, referencia_bk, cliente,
                            factura_subida, pdf_generado, constancia_enviada, integral,
                            codigo_anticipo, n_factura, estado, observaciones, asume_logistics,
                            status_aprob, decision_tomada, area_general, area, email_agencia,
                            sp_created, sp_modified, sp_etag, sede, tipo_anticipo, sincronizado_en)
                        VALUES (
                            :spId, :titulo, :emailUsuario, :fecha, :solicitante, :concepto,
                            :razonSocial, :ruc, :moneda, :importe, :cuenta,
                            :tipoOperacion, :bl, :bk, :cliente,
                            :facturaSubida, :pdfGenerado, :constanciaEnviada, :integral,
                            :codigo, :nFactura, :estado, :observaciones, :asumeLogistics,
                            :statusAprob, :decision, :areaGeneral, :area, :emailAgencia,
                            :creado, :modificado, :etag, :sede, :tipoAnticipo, NOW())
                        ON CONFLICT (sp_id) DO UPDATE SET
                            titulo = EXCLUDED.titulo,
                            email_usuario = EXCLUDED.email_usuario,
                            fecha = EXCLUDED.fecha,
                            solicitante = EXCLUDED.solicitante,
                            concepto = EXCLUDED.concepto,
                            razon_social = EXCLUDED.razon_social,
                            ruc_beneficiario = EXCLUDED.ruc_beneficiario,
                            moneda = EXCLUDED.moneda,
                            importe = EXCLUDED.importe,
                            cuenta_corriente = EXCLUDED.cuenta_corriente,
                            tipo_operacion = EXCLUDED.tipo_operacion,
                            referencia_bl = EXCLUDED.referencia_bl,
                            referencia_bk = EXCLUDED.referencia_bk,
                            cliente = EXCLUDED.cliente,
                            asume_logistics = EXCLUDED.asume_logistics,
                            area_general = EXCLUDED.area_general,
                            area = EXCLUDED.area,
                            email_agencia = EXCLUDED.email_agencia,
                            sp_created = EXCLUDED.sp_created,
                            sede = EXCLUDED.sede,
                            tipo_anticipo = EXCLUDED.tipo_anticipo,
                            factura_subida = EXCLUDED.factura_subida,
                            pdf_generado = EXCLUDED.pdf_generado,
                            constancia_enviada = EXCLUDED.constancia_enviada,
                            n_factura = EXCLUDED.n_factura,
                            estado = EXCLUDED.estado,
                            observaciones = EXCLUDED.observaciones,
                            status_aprob = EXCLUDED.status_aprob,
                            decision_tomada = EXCLUDED.decision_tomada,
                            integral = EXCLUDED.integral,
                            codigo_anticipo = EXCLUDED.codigo_anticipo,
                            sp_modified = EXCLUDED.sp_modified,
                            sp_etag = EXCLUDED.sp_etag,
                            sincronizado_en = NOW(),
                            -- Si vuelve a estar en la lista (restaurado de la papelera), deja de estar archivado.
                            archivado_en = NULL,
                            actualizado_en = NOW()
                        """)
                .param("spId", spId)
                .param("titulo", texto(campos, "Title"))
                .param("emailUsuario", minusculas(texto(campos, "Email_usuario")))
                .param("fecha", marcaTemporal(campos, "Fecha"))
                .param("solicitante", texto(campos, "Solicitante"))
                .param("concepto", texto(campos, "Concepto"))
                .param("razonSocial", texto(campos, "RazonSocial"))
                .param("ruc", texto(campos, "RucBeneficiario"))
                .param("moneda", texto(campos, "Moneda"))
                .param("importe", decimal(campos, "Importe"))
                .param("cuenta", texto(campos, "CuentaCorriente"))
                .param("tipoOperacion", texto(campos, "Tipodeoperaci_x00f3_n"))
                .param("bl", texto(campos, "Referencia"))
                .param("bk", texto(campos, "REFERENCIA_BK"))
                .param("cliente", texto(campos, "Cliente"))
                .param("facturaSubida", campos.path("factura_subida").asBoolean(false))
                .param("pdfGenerado", campos.path("pdf_generado").asBoolean(false))
                .param("constanciaEnviada", campos.path("constancia_enviada").asBoolean(false))
                .param("integral", texto(campos, "Integral"))
                .param("codigo", texto(campos, "C_x00f3_digoAnticipo"))
                .param("nFactura", texto(campos, "NFactura"))
                .param("estado", texto(campos, "Estado"))
                .param("observaciones", texto(campos, "Observaciones"))
                .param("asumeLogistics", texto(campos, "Asume_Logistics"))
                .param("statusAprob", texto(campos, "Status_aprob"))
                .param("decision", entero(campos, "decision_tomada"))
                .param("areaGeneral", texto(campos, "Area_general"))
                .param("area", texto(campos, "Area"))
                .param("emailAgencia", minusculas(texto(campos, "Email_agencia")))
                .param("creado", marcaTemporal(campos, "Created"))
                .param("modificado", marcaTemporal(campos, "Modified"))
                .param("etag", item.path("eTag").asText(null))
                .param("sede", texto(campos, "Sede"))
                .param("tipoAnticipo", texto(campos, "Tipo_anticipo"))
                .update();
        return true;
    }

    private void marcarSync(String clave, String deltaLink, int procesados) {
        jdbc.sql("""
                        UPDATE sync_state
                        SET delta_link = COALESCE(:delta, delta_link),
                            ultima_ejecucion = NOW(),
                            ultimo_error = NULL,
                            elementos_procesados = elementos_procesados + :n
                        WHERE clave = :clave
                        """)
                .param("delta", deltaLink)
                .param("n", (long) procesados)
                .param("clave", clave)
                .update();
    }

    // ---------------------------------------------------------------------------------
    // Conversiones
    // ---------------------------------------------------------------------------------

    private static String texto(JsonNode campos, String nombre) {
        JsonNode n = campos.path(nombre);
        if (n.isMissingNode() || n.isNull()) {
            return null;
        }
        String v = n.asText("").trim();
        return v.isEmpty() ? null : v;
    }

    private static String minusculas(String valor) {
        return valor == null ? null : valor.toLowerCase(Locale.ROOT);
    }

    /**
     * Graph no es consistente con los tipos: los identificadores de las columnas de persona
     * llegan como cadena ({@code "Aprobador_claimsLookupId": "47"}) mientras que las columnas
     * numericas llegan como numero. Confiar en {@code canConvertToInt()} descarta en silencio
     * los primeros, porque para un nodo de texto siempre devuelve false.
     */
    private static Integer entero(JsonNode campos, String nombre) {
        JsonNode n = campos.path(nombre);
        if (n.isMissingNode() || n.isNull()) {
            return null;
        }
        if (n.canConvertToInt()) {
            return n.asInt();
        }
        String texto = n.asText("").trim();
        if (texto.isEmpty()) {
            return null;
        }
        try {
            return Integer.valueOf(texto);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static BigDecimal decimal(JsonNode campos, String nombre) {
        JsonNode n = campos.path(nombre);
        if (n.isMissingNode() || n.isNull()) {
            return null;
        }
        if (n.isNumber()) {
            return n.decimalValue();
        }
        String texto = n.asText("").trim();
        if (texto.isEmpty()) {
            return null;
        }
        try {
            return new BigDecimal(texto);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * Graph entrega las fechas en ISO 8601 con zona, sin la ambiguedad del export a CSV, que
     * las escribia en el formato local del sitio y obligaba a suponer la zona.
     */
    private static java.sql.Timestamp marcaTemporal(JsonNode campos, String nombre) {
        String valor = texto(campos, nombre);
        if (valor == null) {
            return null;
        }
        try {
            Instant instante = OffsetDateTime.parse(valor).toInstant();
            return java.sql.Timestamp.from(instante);
        } catch (Exception e) {
            try {
                return java.sql.Timestamp.from(Instant.parse(valor));
            } catch (Exception ignored) {
                log.debug("Fecha no reconocida en {}: '{}'", nombre, valor);
                return null;
            }
        }
    }
}
