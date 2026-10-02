package com.dpworld.paycontrol.service;

import com.dpworld.paycontrol.domain.Anticipo;
import com.dpworld.paycontrol.graph.DirectorioCorreoClient;
import com.dpworld.paycontrol.security.AuditService;
import com.dpworld.paycontrol.security.AuthenticatedUser;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Destinatarios del correo de registro (docs/specs/destinatarios-registro.md).
 *
 * <p>Cada area general tiene su lista (la edita el administrador general) y cada area especifica
 * puede anadir la suya (la edita tambien su administrador de area). Un destinatario va en Para o en
 * CC y puede limitarse a una sede. Quien registra, el ejecutivo y la agencia no estan aqui: van
 * siempre, los pone {@link CorreoService}.
 */
@Service
public class DestinatariosService {

    private static final Logger log = LoggerFactory.getLogger(DestinatariosService.class);

    public enum Modo { ACTIVO, PRUEBA }

    private final JdbcClient jdbc;
    private final IdentidadService identidad;
    private final DirectorioCorreoClient directorio;
    private final AuditService audit;

    public DestinatariosService(JdbcClient jdbc, IdentidadService identidad, DirectorioCorreoClient directorio,
                                AuditService audit) {
        this.jdbc = jdbc;
        this.identidad = identidad;
        this.directorio = directorio;
        this.audit = audit;
    }

    // ---------------------------------------------------------------------------------
    // Al enviar
    // ---------------------------------------------------------------------------------

    public record Resueltos(List<String> para, List<String> cc) {
    }

    /** Destinatarios configurados para este anticipo: su area general, su area especifica y su sede. */
    public Resueltos resolver(Anticipo a) {
        return resolver(a.getAreaGeneral() == null ? a.getArea() : a.getAreaGeneral(), a.getArea(), a.getSede());
    }

    public Resueltos resolver(String areaGeneral, String area, String sede) {
        Optional<String> clave = claveDeAreaGeneral(areaGeneral);
        if (clave.isEmpty()) {
            log.warn("Area general '{}' sin configuracion de destinatarios", areaGeneral);
            return new Resueltos(List.of(), List.of());
        }
        Long areaId = idDeArea(clave.get(), area).orElse(null);
        LinkedHashSet<String> para = new LinkedHashSet<>();
        LinkedHashSet<String> cc = new LinkedHashSet<>();
        jdbc.sql("""
                    SELECT campo, email FROM correo_destinatario
                     WHERE activo AND area_general_clave = :g
                       AND (area_id IS NULL OR area_id = :a)
                       AND (sede IS NULL OR upper(sede) = upper(:s))
                     ORDER BY area_id NULLS FIRST, id
                    """)
                .param("g", clave.get()).param("a", areaId).param("s", sede == null ? "" : sede.trim())
                .query((rs, n) -> Map.entry(rs.getString("campo"), rs.getString("email")))
                .list()
                .forEach(e -> ("PARA".equals(e.getKey()) ? para : cc).add(e.getValue()));
        cc.removeAll(para);
        return new Resueltos(List.copyOf(para), List.copyOf(cc));
    }

    public Modo modo() {
        return jdbc.sql("SELECT valor FROM correo_registro_config WHERE clave = 'modo'")
                .query(String.class).optional().map(Modo::valueOf).orElse(Modo.ACTIVO);
    }

    @Transactional
    public void cambiarModo(Modo nuevo, AuthenticatedUser usuario) {
        exigirAdminGeneral(usuario);
        Modo anterior = modo();
        jdbc.sql("""
                    INSERT INTO correo_registro_config (clave, valor, actualizado_por) VALUES ('modo', :v, :p)
                    ON CONFLICT (clave) DO UPDATE SET valor = :v, actualizado_por = :p, actualizado_en = NOW()
                    """)
                .param("v", nuevo.name()).param("p", usuario.email()).update();
        audit.ok(usuario.email(), "CORREO_REGISTRO_MODO", "correo-registro/modo",
                Map.of("de", anterior.name(), "a", nuevo.name()));
    }

    // ---------------------------------------------------------------------------------
    // Configuracion
    // ---------------------------------------------------------------------------------

    public record Destinatario(long id, String campo, String email, String nombre, String tipo, String sede,
                               Boolean enDirectorio) {
    }

    public record AreaEspecifica(long id, String etiqueta, boolean editable, List<Destinatario> destinatarios) {
    }

    public record AreaGeneral(String clave, String etiqueta, boolean editable, List<Destinatario> destinatarios,
                              List<AreaEspecifica> areas) {
    }

    /**
     * Lo que ve quien abre la configuracion. El administrador general, todo. El de area, las areas
     * generales de sus areas: la lista general solo para leer y sus areas para editar.
     */
    public List<AreaGeneral> listar(AuthenticatedUser usuario) {
        boolean general = usuario.isAdmin();
        Set<String> suyas = general ? Set.of() : identidad.areasAdministradas(usuario.email());
        if (!general && suyas.isEmpty()) {
            throw new ReglaNegocioException("Solo los administradores configuran los correos de registro");
        }
        record Fila(long id, Long areaId, String g, String campo, String email, String nombre, String tipo,
                    String sede, Boolean enDirectorio) {
        }
        List<Fila> filas = jdbc.sql("""
                    SELECT id, area_id, area_general_clave, campo, email, nombre, tipo, sede, en_directorio
                      FROM correo_destinatario WHERE activo ORDER BY campo DESC, nombre NULLS LAST, email
                    """)
                .query((rs, n) -> new Fila(rs.getLong("id"), (Long) rs.getObject("area_id"),
                        rs.getString("area_general_clave"), rs.getString("campo"), rs.getString("email"),
                        rs.getString("nombre"), rs.getString("tipo"), rs.getString("sede"),
                        (Boolean) rs.getObject("en_directorio")))
                .list();

        List<AreaGeneral> resultado = new ArrayList<>();
        for (Map<String, Object> g : jdbc.sql("SELECT clave, etiqueta FROM area_general ORDER BY etiqueta")
                .query().listOfRows()) {
            String claveG = (String) g.get("clave");
            List<AreaEspecifica> areas = new ArrayList<>();
            for (Map<String, Object> a : jdbc.sql("""
                        SELECT id, etiqueta FROM area WHERE area_general_clave = :g AND activo ORDER BY orden, etiqueta
                        """).param("g", claveG).query().listOfRows()) {
                long id = ((Number) a.get("id")).longValue();
                String etiqueta = (String) a.get("etiqueta");
                boolean editable = general || suyas.contains(etiqueta.trim().toUpperCase(Locale.ROOT));
                if (!general && !editable) {
                    continue;
                }
                areas.add(new AreaEspecifica(id, etiqueta, editable, filas.stream()
                        .filter(f -> f.areaId() != null && f.areaId() == id)
                        .map(f -> new Destinatario(f.id(), f.campo(), f.email(), f.nombre(), f.tipo(), f.sede(),
                                f.enDirectorio()))
                        .toList()));
            }
            if (!general && areas.isEmpty()) {
                continue;
            }
            resultado.add(new AreaGeneral(claveG, (String) g.get("etiqueta"), general, filas.stream()
                    .filter(f -> f.areaId() == null && f.g().equals(claveG))
                    .map(f -> new Destinatario(f.id(), f.campo(), f.email(), f.nombre(), f.tipo(), f.sede(),
                            f.enDirectorio()))
                    .toList(), areas));
        }
        return resultado;
    }

    public record Nuevo(String areaGeneral, Long areaId, String sede, String campo, String email) {
    }

    /**
     * Anade un destinatario. El correo se vuelve a buscar en el directorio aqui: lo que manda el
     * navegador no se cree, y asi no se puede colar una direccion que no sea de una persona o una
     * lista reales.
     */
    @Transactional
    public Destinatario agregar(Nuevo n, AuthenticatedUser usuario) {
        String claveG = jdbc.sql("SELECT clave FROM area_general WHERE clave = :g")
                .param("g", n.areaGeneral() == null ? "" : n.areaGeneral()).query(String.class).optional()
                .orElseThrow(() -> new ReglaNegocioException("El área general no existe"));
        if (n.areaId() != null) {
            boolean deEsaArea = jdbc.sql("SELECT EXISTS (SELECT 1 FROM area WHERE id = :a AND area_general_clave = :g)")
                    .param("a", n.areaId()).param("g", claveG).query(Boolean.class).single();
            if (!deEsaArea) {
                throw new ReglaNegocioException("El área específica no pertenece a esa área general");
            }
        }
        exigirPuedeEditar(usuario, n.areaId());
        String campo = n.campo() == null ? "" : n.campo().trim().toUpperCase(Locale.ROOT);
        if (!Set.of("PARA", "CC").contains(campo)) {
            throw new ReglaNegocioException("campo", "Indique si va en Para o en CC");
        }
        String sede = n.sede() == null || n.sede().isBlank() ? null : n.sede().trim().toUpperCase(Locale.ROOT);
        if (sede != null && !Sedes.OPCIONES.contains(sede)) {
            throw new ReglaNegocioException("sede", "La sede indicada no existe");
        }
        DirectorioCorreoClient.Entrada e = directorio.porCorreo(n.email())
                .orElseThrow(() -> new ReglaNegocioException("email",
                        "Ese correo no es de una persona ni de una lista del directorio"));
        try {
            long id = jdbc.sql("""
                        INSERT INTO correo_destinatario (area_general_clave, area_id, sede, campo, email, nombre, tipo,
                                                         en_directorio, comprobado_en, creado_por)
                        VALUES (:g, :a, :s, :c, :e, :n, :t, TRUE, NOW(), :p) RETURNING id
                        """)
                    .param("g", claveG).param("a", n.areaId()).param("s", sede).param("c", campo)
                    .param("e", e.correo()).param("n", e.nombre()).param("t", e.tipo()).param("p", usuario.email())
                    .query(Long.class).single();
            audit.ok(usuario.email(), "CORREO_REGISTRO_AGREGAR", "correo-registro/" + claveG,
                    Map.of("email", e.correo(), "campo", campo, "area", n.areaId() == null ? "" : n.areaId(),
                            "sede", sede == null ? "" : sede));
            return new Destinatario(id, campo, e.correo(), e.nombre(), e.tipo(), sede, true);
        } catch (org.springframework.dao.DuplicateKeyException dup) {
            throw new ReglaNegocioException("email", "Ese correo ya está en este lugar");
        }
    }

    @Transactional
    public void quitar(long id, AuthenticatedUser usuario) {
        record Fila(Long areaId, String email, String g) {
        }
        Fila f = jdbc.sql("SELECT area_id, email, area_general_clave FROM correo_destinatario WHERE id = :id AND activo")
                .param("id", id)
                .query((rs, n) -> new Fila((Long) rs.getObject("area_id"), rs.getString("email"),
                        rs.getString("area_general_clave")))
                .optional().orElseThrow(() -> new ReglaNegocioException("Ese destinatario ya no está"));
        exigirPuedeEditar(usuario, f.areaId());
        // No se borra: queda quien lo quito y cuando.
        jdbc.sql("UPDATE correo_destinatario SET activo = FALSE, quitado_por = :p, quitado_en = NOW() WHERE id = :id")
                .param("p", usuario.email()).param("id", id).update();
        audit.ok(usuario.email(), "CORREO_REGISTRO_QUITAR", "correo-registro/" + f.g(), Map.of("email", f.email()));
    }

    /** Vuelve a buscar cada direccion en el directorio y marca las que ya no existen. */
    @Transactional
    public int comprobar(AuthenticatedUser usuario) {
        exigirAdminGeneral(usuario);
        int faltan = 0;
        for (String email : jdbc.sql("SELECT DISTINCT email FROM correo_destinatario WHERE activo")
                .query(String.class).list()) {
            Optional<DirectorioCorreoClient.Entrada> e = directorio.porCorreo(email);
            jdbc.sql("""
                        UPDATE correo_destinatario SET en_directorio = :d, comprobado_en = NOW(),
                               nombre = coalesce(:n, nombre), tipo = coalesce(:t, tipo)
                         WHERE email = :e AND activo
                        """)
                    .param("d", e.isPresent()).param("n", e.map(DirectorioCorreoClient.Entrada::nombre).orElse(null))
                    .param("t", e.map(DirectorioCorreoClient.Entrada::tipo).orElse(null)).param("e", email)
                    .update();
            if (e.isEmpty()) {
                faltan++;
            }
        }
        audit.ok(usuario.email(), "CORREO_REGISTRO_COMPROBAR", "correo-registro", Map.of("faltan", faltan));
        return faltan;
    }

    /** Puede configurar algo: administrador general o de alguna area. */
    public void exigirAlgunaArea(AuthenticatedUser usuario) {
        if (!usuario.isAdmin() && identidad.areasAdministradas(usuario.email()).isEmpty()) {
            throw new ReglaNegocioException("Solo los administradores configuran los correos de registro");
        }
    }

    public void exigirAdminGeneral(AuthenticatedUser usuario) {
        if (!usuario.isAdmin()) {
            throw new ReglaNegocioException("Solo un administrador general puede hacer esto");
        }
    }

    /** La lista general, solo el administrador general; un area especifica, tambien su administrador. */
    private void exigirPuedeEditar(AuthenticatedUser usuario, Long areaId) {
        if (usuario.isAdmin()) {
            return;
        }
        if (areaId == null) {
            throw new ReglaNegocioException("La lista de un área general solo la cambia un administrador general");
        }
        String etiqueta = jdbc.sql("SELECT etiqueta FROM area WHERE id = :a").param("a", areaId)
                .query(String.class).optional().orElse("");
        if (!identidad.areasAdministradas(usuario.email()).contains(etiqueta.trim().toUpperCase(Locale.ROOT))) {
            throw new ReglaNegocioException("Solo puede cambiar los destinatarios de las áreas que administra");
        }
    }

    // ---------------------------------------------------------------------------------
    // Correspondencia entre lo que guarda el anticipo y las tablas de areas
    // ---------------------------------------------------------------------------------

    /** El anticipo guarda la etiqueta («Servicios Logísticos Integrales»); la tabla, la clave. */
    Optional<String> claveDeAreaGeneral(String areaGeneral) {
        String buscada = normalizar(areaGeneral);
        if (buscada.isEmpty()) {
            return Optional.empty();
        }
        return jdbc.sql("SELECT clave, etiqueta FROM area_general").query().listOfRows().stream()
                .filter(r -> buscada.equals(normalizar((String) r.get("etiqueta")))
                        || buscada.equals(normalizar(((String) r.get("clave")).replace('_', ' '))))
                .map(r -> (String) r.get("clave"))
                .findFirst();
    }

    Optional<Long> idDeArea(String claveGeneral, String area) {
        String buscada = normalizar(area);
        if (buscada.isEmpty()) {
            return Optional.empty();
        }
        return jdbc.sql("SELECT id, etiqueta FROM area WHERE area_general_clave = :g").param("g", claveGeneral)
                .query().listOfRows().stream()
                .filter(r -> buscada.equals(normalizar((String) r.get("etiqueta"))))
                .map(r -> ((Number) r.get("id")).longValue())
                .findFirst();
    }

    static String normalizar(String texto) {
        if (texto == null) {
            return "";
        }
        return Normalizer.normalize(texto, Normalizer.Form.NFD).replaceAll("\\p{M}", "")
                .trim().replaceAll("\\s+", " ").toUpperCase(Locale.ROOT);
    }
}
