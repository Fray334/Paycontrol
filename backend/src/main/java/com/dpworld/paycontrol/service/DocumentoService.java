package com.dpworld.paycontrol.service;

import com.dpworld.paycontrol.domain.Anticipo;
import com.dpworld.paycontrol.graph.SharePointRestClient;
import com.dpworld.paycontrol.repo.AnticipoRepository;
import com.dpworld.paycontrol.security.AuditService;
import com.dpworld.paycontrol.security.AuthenticatedUser;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

/**
 * Repositorio documental del anticipo: lo que ya esta en SharePoint y lo que nace aqui.
 *
 * <h2>Por que hay un espejo y no solo enlaces</h2>
 *
 * El area de Costos tiene que abrir la factura para comprobarla, y despues adjuntar el acta y la
 * orden de compra. Mandarles a SharePoint parte el proceso en dos sistemas y deja sin registrar
 * quien miro que. Con el espejo, la aplicacion decide quien ve cada documento y lo sirve ella.
 *
 * <h2>Que se copia y que no</h2>
 *
 * De los adjuntos de SharePoint se replica <b>siempre la ficha</b> y <b>el contenido solo cuando
 * alguien lo abre</b>, que luego queda cacheado. Copiar los 3 642 por adelantado serian gigabytes
 * que en su mayoria nadie va a mirar, y cada uno consume una llamada al token.
 *
 * <p>Los documentos propios del flujo —acta, orden de compra, sustentos— no existen en SharePoint:
 * para ellos esta tabla es el original, no una copia.
 *
 * <h2>El contador de adjuntos</h2>
 *
 * {@code anticipo.adjuntos_count} venia de la columna "Datos adjuntos" del CSV, que en SharePoint
 * es un indicador si/no. Un anticipo con cuatro archivos mostraba 1, y los creados despues de la
 * importacion mostraban 0 porque la sincronizacion en vivo nunca lo tocaba. Aqui se recalcula con
 * la cantidad real cada vez que se repasa el catalogo.
 */
@Service
public class DocumentoService {

    private static final Logger log = LoggerFactory.getLogger(DocumentoService.class);

    /** Cada repaso del catalogo cuesta una llamada REST; no tiene sentido repetirlo al instante. */
    private static final long MINUTOS_ENTRE_REPASOS = 10;

    /**
     * Tope por archivo. Coincide a proposito con spring.servlet.multipart.max-file-size: si fuera
     * mayor, Tomcat cortaria la peticion antes de llegar aqui y el usuario veria un error generico
     * de servidor en lugar del mensaje que explica el limite.
     */
    private static final long MAX_BYTES = 15L * 1024 * 1024;

    private static final List<String> TIPOS =
            List.of("FACTURA", "ACTA", "ORDEN_COMPRA", "SUSTENTO", "CONSTANCIA", "OTRO");

    private final JdbcClient jdbc;
    private final SharePointRestClient sharePoint;
    private final AnticipoRepository anticipos;
    private final IdentidadService identidad;
    private final AuditService audit;

    public DocumentoService(JdbcClient jdbc,
                            SharePointRestClient sharePoint,
                            AnticipoRepository anticipos,
                            IdentidadService identidad,
                            AuditService audit) {
        this.jdbc = jdbc;
        this.sharePoint = sharePoint;
        this.anticipos = anticipos;
        this.identidad = identidad;
        this.audit = audit;
    }

    public record Documento(long id, String origen, String tipo, String nombre, String contentType,
                            Long tamano, boolean enCache, String subidoPor, String nota,
                            Instant creadoEn) {
    }

    public record Contenido(String nombre, String contentType, byte[] bytes) {
    }

    // ---------------------------------------------------------------------------------
    // Consulta
    // ---------------------------------------------------------------------------------

    /**
     * Documentos del anticipo, repasando antes el catalogo de SharePoint si toca.
     *
     * <p>El repaso va aqui, en la lectura, y no en la sincronizacion general a proposito:
     * enumerar adjuntos exige una llamada por elemento, asi que barrer los 4 433 anticipos en
     * cada pasada costaria mas que todo el resto de la sincronizacion junta. Repasar el que
     * alguien esta mirando reparte ese coste sobre el uso real.
     */
    @Transactional
    public List<Documento> listar(long anticipoSpId, AuthenticatedUser usuario) {
        Anticipo anticipo = exigirAcceso(anticipoSpId, usuario);
        if (tocaRepasar(anticipo)) {
            try {
                repasarCatalogo(anticipoSpId);
            } catch (Exception e) {
                // Un fallo del origen no debe ocultar lo que ya esta replicado.
                log.warn("No se pudo repasar el catalogo del anticipo {}: {}",
                        anticipoSpId, e.getMessage());
            }
        }
        return consultar(anticipoSpId);
    }

    private List<Documento> consultar(long anticipoSpId) {
        return jdbc.sql("""
                    SELECT id, origen, tipo, nombre, content_type, tamano,
                           contenido IS NOT NULL AS en_cache, subido_por, nota, creado_en
                    FROM documento
                    WHERE anticipo_sp_id = :id AND activo
                    ORDER BY creado_en, id
                    """)
                .param("id", anticipoSpId)
                .query((rs, n) -> new Documento(
                        rs.getLong("id"),
                        rs.getString("origen"),
                        rs.getString("tipo"),
                        rs.getString("nombre"),
                        rs.getString("content_type"),
                        rs.getObject("tamano") == null ? null : rs.getLong("tamano"),
                        rs.getBoolean("en_cache"),
                        rs.getString("subido_por"),
                        rs.getString("nota"),
                        rs.getTimestamp("creado_en").toInstant()))
                .list();
    }

    /**
     * Devuelve el contenido, trayendolo de SharePoint la primera vez.
     *
     * <p>Siempre pasa por la aplicacion: servir un enlace directo al sitio delegaria el permiso
     * en SharePoint, donde el reparto de accesos es otro y no distingue entre quien rindio, el
     * ejecutivo a cuyo nombre se pidio y las areas del flujo.
     */
    @Transactional
    public Contenido contenido(long documentoId, AuthenticatedUser usuario) {
        Ficha ficha = jdbc.sql("""
                        SELECT id, anticipo_sp_id, nombre, content_type, ruta_servidor,
                               contenido IS NOT NULL AS en_cache
                        FROM documento WHERE id = :id AND activo
                        """)
                .param("id", documentoId)
                .query((rs, n) -> new Ficha(
                        rs.getLong("anticipo_sp_id"),
                        rs.getString("nombre"),
                        rs.getString("content_type"),
                        rs.getString("ruta_servidor"),
                        rs.getBoolean("en_cache")))
                .optional()
                .orElseThrow(() -> new ReglaNegocioException("El documento no existe"));

        exigirAcceso(ficha.anticipoSpId(), usuario);

        byte[] bytes;
        if (ficha.enCache()) {
            bytes = jdbc.sql("SELECT contenido FROM documento WHERE id = :id")
                    .param("id", documentoId)
                    .query(byte[].class)
                    .single();
        } else {
            bytes = sharePoint.descargarAdjunto(ficha.rutaServidor());
            guardarEnCache(documentoId, bytes);
        }

        audit.ok(usuario.email(), "DOCUMENTO_DESCARGADO", "anticipo/" + ficha.anticipoSpId(),
                Map.of("documento", documentoId, "nombre", String.valueOf(ficha.nombre())));

        String tipo = ficha.contentType() == null ? "application/octet-stream" : ficha.contentType();
        return new Contenido(ficha.nombre(), tipo, bytes);
    }

    private record Ficha(long anticipoSpId, String nombre, String contentType, String rutaServidor,
                         boolean enCache) {
    }

    private void guardarEnCache(long documentoId, byte[] bytes) {
        jdbc.sql("""
                    UPDATE documento
                    SET contenido = :bytes, tamano = :tamano, sha256 = :hash,
                        descargado_en = NOW(), actualizado_en = NOW()
                    WHERE id = :id
                    """)
                .param("bytes", bytes)
                .param("tamano", (long) bytes.length)
                .param("hash", huella(bytes))
                .param("id", documentoId)
                .update();
    }

    // ---------------------------------------------------------------------------------
    // Replica del catalogo
    // ---------------------------------------------------------------------------------

    /** Sincroniza la ficha de los adjuntos de SharePoint. No descarga contenido. */
    @Transactional
    public int repasarCatalogo(long anticipoSpId) {
        List<SharePointRestClient.Adjunto> enOrigen = sharePoint.listarAdjuntos(anticipoSpId);

        for (SharePointRestClient.Adjunto a : enOrigen) {
            jdbc.sql("""
                        INSERT INTO documento (anticipo_sp_id, origen, tipo, nombre, content_type,
                                               ruta_servidor)
                        VALUES (:id, 'SHAREPOINT', :tipo, :nombre, :contentType, :ruta)
                        ON CONFLICT (anticipo_sp_id, nombre) WHERE origen = 'SHAREPOINT'
                        DO UPDATE SET ruta_servidor = EXCLUDED.ruta_servidor,
                                      activo = TRUE,
                                      actualizado_en = NOW()
                        """)
                    .param("id", anticipoSpId)
                    .param("tipo", clasificar(a.nombre()))
                    .param("nombre", a.nombre())
                    .param("contentType", tipoMime(a.nombre()))
                    .param("ruta", a.rutaServidor())
                    .update();
        }

        // Lo que desaparecio del origen se desactiva, no se borra: puede estar citado en el
        // historial del expediente, y perder la ficha borraria la prueba de que existio.
        List<String> nombres = enOrigen.stream().map(SharePointRestClient.Adjunto::nombre).toList();
        int retirados = jdbc.sql("""
                        UPDATE documento SET activo = FALSE, actualizado_en = NOW()
                        WHERE anticipo_sp_id = :id AND origen = 'SHAREPOINT' AND activo
                          AND nombre NOT IN (:nombres)
                        """)
                .param("id", anticipoSpId)
                // Un IN vacio no es SQL valido, y el nombre de un adjunto nunca esta en blanco.
                .param("nombres", nombres.isEmpty() ? List.of("") : nombres)
                .update();

        jdbc.sql("""
                    UPDATE anticipo
                    SET documentos_revisados_en = NOW(),
                        adjuntos_count = (SELECT COUNT(*) FROM documento d
                                          WHERE d.anticipo_sp_id = anticipo.sp_id AND d.activo)
                    WHERE sp_id = :id
                    """)
                .param("id", anticipoSpId)
                .update();

        if (retirados > 0) {
            log.info("Anticipo {}: {} documento(s) ya no estan en SharePoint", anticipoSpId, retirados);
        }
        return enOrigen.size();
    }

    /**
     * Cuando merece la pena volver a preguntar a SharePoint.
     *
     * <p>La tercera condicion no es redundante: un catalogo vacio significa que nunca se vio
     * nada, y esperar diez minutos a comprobarlo esconde justo el caso en el que alguien
     * acaba de adjuntar algo y no lo encuentra.
     */
    private boolean tocaRepasar(Anticipo anticipo) {
        Instant ultimo = anticipo.getDocumentosRevisadosEn();
        if (ultimo == null
            || ultimo.isBefore(Instant.now().minusSeconds(MINUTOS_ENTRE_REPASOS * 60))) {
            return true;
        }
        Integer replicados = jdbc.sql("""
                        SELECT COUNT(*) FROM documento
                        WHERE anticipo_sp_id = :id AND activo AND origen = 'SHAREPOINT'
                        """)
                .param("id", anticipo.getSpId())
                .query(Integer.class)
                .single();
        return replicados == null || replicados == 0;
    }

    // ---------------------------------------------------------------------------------
    // Documentos propios
    // ---------------------------------------------------------------------------------

    /** Sube un documento que nace en la aplicacion: acta, orden de compra o sustento. */
    @Transactional
    public Documento subir(long anticipoSpId, String tipo, String nota, MultipartFile archivo,
                           AuthenticatedUser usuario) {
        exigirAcceso(anticipoSpId, usuario);
        if (archivo == null || archivo.isEmpty()) {
            throw new ReglaNegocioException("Adjunte un archivo");
        }
        if (archivo.getSize() > MAX_BYTES) {
            throw new ReglaNegocioException("El archivo supera el tamaño máximo permitido");
        }
        String limpio = SharePointRestClient.sanearNombre(archivo.getOriginalFilename());

        byte[] bytes;
        try {
            bytes = archivo.getBytes();
        } catch (java.io.IOException e) {
            throw new ReglaNegocioException("No se pudo leer el archivo");
        }

        String tipoFinal = tipoValido(tipo);
        exigirPuedeAportar(tipoFinal, usuario);
        Long id = jdbc.sql("""
                        INSERT INTO documento (anticipo_sp_id, origen, tipo, nombre, content_type,
                                               tamano, sha256, contenido, subido_por, nota,
                                               descargado_en)
                        VALUES (:id, 'APLICACION', :tipo, :nombre, :contentType, :tamano, :hash,
                                :bytes, :usuario, :nota, NOW())
                        RETURNING id
                        """)
                .param("id", anticipoSpId)
                .param("tipo", tipoFinal)
                .param("nombre", limpio)
                .param("contentType", archivo.getContentType())
                .param("tamano", (long) bytes.length)
                .param("hash", huella(bytes))
                .param("bytes", bytes)
                .param("usuario", usuario.email())
                .param("nota", nota)
                .query(Long.class)
                .single();

        audit.ok(usuario.email(), "DOCUMENTO_SUBIDO", "anticipo/" + anticipoSpId,
                Map.of("documento", id, "tipo", tipoFinal, "nombre", limpio));

        return consultar(anticipoSpId).stream().filter(d -> d.id() == id).findFirst()
                .orElseThrow(() -> new ReglaNegocioException("No se pudo registrar el documento"));
    }

    // ---------------------------------------------------------------------------------
    // Utilidades
    // ---------------------------------------------------------------------------------

    /**
     * Quien puede ver los documentos de un anticipo.
     *
     * <p>Dos vias: quien participa en la rendicion (el que la registro, el ejecutivo a cuyo
     * nombre se pidio, o un administrador), y las areas del flujo documental dentro de su
     * alcance. Costos necesita abrir la factura para revisarla, y si no pudiera, el modulo entero
     * no serviria para lo que existe.
     */
    private Anticipo exigirAcceso(long anticipoSpId, AuthenticatedUser usuario) {
        Anticipo anticipo = anticipos.findById(anticipoSpId)
                .orElseThrow(() -> new ReglaNegocioException("El anticipo indicado no existe"));

        boolean permitido = identidad.puedeRendir(
                anticipo.getEmailUsuario(), anticipo.getSolicitante(), anticipo.getArea(),
                usuario.email(), usuario.isAdmin())
                || esDeSuFlujo(anticipo, usuario);
        if (!permitido) {
            audit.denegado(usuario.email(), "DOCUMENTO_ACCESO_AJENO",
                    "anticipo/" + anticipoSpId, Map.of());
            throw new ReglaNegocioException("No tiene acceso a los documentos de este anticipo");
        }
        return anticipo;
    }

    /**
     * Cierto si alguna bandeja del usuario alcanza el area general del anticipo.
     *
     * <p>El alcance sale de {@code rol_alcance}: Costos solo ve "Costos" y "Servicios Logisticos
     * Integrales", mientras que Mesa de Partes y Contabilidad son transversales y no tienen
     * limite. Se comprueba el area, no el estado: un expediente ya cerrado sigue siendo
     * consultable por el area que lo tramito.
     */
    private boolean esDeSuFlujo(Anticipo anticipo, AuthenticatedUser usuario) {
        for (AuthenticatedUser.Role rol : List.of(AuthenticatedUser.Role.COSTOS,
                AuthenticatedUser.Role.MESA_PARTES, AuthenticatedUser.Role.CONTABILIDAD)) {
            if (!usuario.tieneRol(rol)) {
                continue;
            }
            java.util.Set<String> areas = identidad.alcanceDelRol(rol);
            if (areas.isEmpty() || areas.contains(anticipo.getAreaGeneral())) {
                return true;
            }
        }
        return false;
    }

    /**
     * Solo Costos aporta el acta y la orden de compra.
     *
     * <p>Es el reparto del proceso: quien rinde adjunta la factura por el modulo de rendicion, y
     * los demas intercambios del flujo son observaciones de texto. Sin esta comprobacion, el
     * desplegable de la interfaz seria la unica barrera, y basta con una peticion directa para
     * saltarsela.
     */
    private void exigirPuedeAportar(String tipo, AuthenticatedUser usuario) {
        if (List.of("ACTA", "ORDEN_COMPRA").contains(tipo)
            && !usuario.tieneRol(AuthenticatedUser.Role.COSTOS)) {
            throw new ReglaNegocioException(
                    "El acta y la orden de compra las adjunta el área de Costos");
        }
    }

    private static String tipoValido(String tipo) {
        String t = tipo == null ? "OTRO" : tipo.trim().toUpperCase(Locale.ROOT);
        return TIPOS.contains(t) ? t : "OTRO";
    }

    /**
     * Deduce el tipo por el nombre del archivo.
     *
     * <p>Es una pista, no una clasificacion fiable: los nombres siguen la convencion
     * {@code RUC_n_SERIE-NUMERO.pdf} para las facturas y {@code CODIGO.pdf} para la constancia
     * del anticipo, pero nada obliga a respetarla. Sirve para ordenar la vista, no para decidir.
     */
    private static String clasificar(String nombre) {
        String n = nombre == null ? "" : nombre.toUpperCase(Locale.ROOT);
        if (n.matches("^(VBP|VB|GI|SE)\\d+.*")) {
            return "CONSTANCIA";
        }
        if (n.matches("^\\d{11}_.*")) {
            return "FACTURA";
        }
        return "OTRO";
    }

    private static String tipoMime(String nombre) {
        String n = nombre == null ? "" : nombre.toLowerCase(Locale.ROOT);
        if (n.endsWith(".pdf")) {
            return "application/pdf";
        }
        if (n.endsWith(".png")) {
            return "image/png";
        }
        if (n.endsWith(".jpg") || n.endsWith(".jpeg")) {
            return "image/jpeg";
        }
        if (n.endsWith(".xlsx")) {
            return "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
        }
        if (n.endsWith(".docx")) {
            return "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
        }
        return "application/octet-stream";
    }

    private static String huella(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 deberia estar siempre disponible", e);
        }
    }
}
