package com.dpworld.paycontrol.service;

import java.math.BigDecimal;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Administracion de los aprobadores fijos por area.
 *
 * <p>En el flujo original estos correos estaban escritos dentro de cada accion de Power
 * Automate: cambiar un aprobador exigia editar el flujo y volver a publicarlo, y nadie fuera
 * del equipo tecnico podia hacerlo. Aqui son datos.
 *
 * <p>Cada regla puede acotarse por tramo de importe, algo que el flujo no permitia: la
 * condicion estaba en el propio flujo y era la misma para toda el area.
 */
@Service
public class AprobadorReglaService {

    private static final Logger log = LoggerFactory.getLogger(AprobadorReglaService.class);

    private final JdbcClient jdbc;
    private final SpUserService spUsers;

    public AprobadorReglaService(JdbcClient jdbc, SpUserService spUsers) {
        this.jdbc = jdbc;
        this.spUsers = spUsers;
    }

    /**
     * @param lookupId identificador en el sitio de anticipos; nulo si aun no se ha resuelto.
     *                 Un aprobador sin resolver NO llega a la cadena: se omite en silencio,
     *                 asi que la pantalla debe poder avisar.
     */
    public record Regla(Long id, String areaClave, String email, BigDecimal importeMin,
                        BigDecimal importeMax, int orden, boolean activo, Integer lookupId) {
    }

    public record Peticion(String areaClave, String email, BigDecimal importeMin,
                           BigDecimal importeMax, Integer orden, Boolean activo) {
    }

    public List<Regla> listar() {
        return jdbc.sql("""
                        SELECT id, area_clave, email, importe_min, importe_max, orden, activo
                        FROM aprobador_regla
                        ORDER BY area_clave, orden, importe_min
                        """)
                .query((rs, n) -> new Regla(
                        rs.getLong("id"),
                        rs.getString("area_clave"),
                        rs.getString("email"),
                        rs.getBigDecimal("importe_min"),
                        rs.getBigDecimal("importe_max"),
                        rs.getInt("orden"),
                        rs.getBoolean("activo"),
                        spUsers.lookupIdCacheado(rs.getString("email")).orElse(null)))
                .list();
    }

    @Transactional
    public Regla crear(Peticion peticion) {
        String area = validarArea(peticion.areaClave());
        String email = validarEmail(peticion.email());
        BigDecimal min = peticion.importeMin() == null ? BigDecimal.ZERO : peticion.importeMin();
        BigDecimal max = peticion.importeMax();
        validarTramo(min, max);

        if (existeSolape(area, email, min, max, null)) {
            throw new ReglaNegocioException("importeMin",
                    "Ya hay una regla para " + email + " en " + area + " que cubre ese tramo de importe");
        }

        Long id = jdbc.sql("""
                        INSERT INTO aprobador_regla (area_clave, email, importe_min, importe_max, orden, activo)
                        VALUES (:area, :email, :min, :max, :orden, :activo)
                        RETURNING id
                        """)
                .param("area", area)
                .param("email", email)
                .param("min", min)
                .param("max", max)
                .param("orden", peticion.orden() == null ? siguienteOrden(area) : peticion.orden())
                .param("activo", peticion.activo() == null || peticion.activo())
                .query(Long.class)
                .single();

        log.info("Alta de aprobador {} en el area {} (tramo {} - {})", email, area, min, max);
        return buscar(id);
    }

    @Transactional
    public Regla actualizar(long id, Peticion peticion) {
        Regla actual = buscar(id);
        String area = peticion.areaClave() == null ? actual.areaClave() : validarArea(peticion.areaClave());
        String email = peticion.email() == null ? actual.email() : validarEmail(peticion.email());
        BigDecimal min = peticion.importeMin() == null ? actual.importeMin() : peticion.importeMin();
        BigDecimal max = peticion.importeMax() == null ? actual.importeMax() : peticion.importeMax();
        validarTramo(min, max);

        if (existeSolape(area, email, min, max, id)) {
            throw new ReglaNegocioException("importeMin",
                    "Ya hay otra regla para " + email + " en " + area + " que cubre ese tramo de importe");
        }

        jdbc.sql("""
                        UPDATE aprobador_regla
                        SET area_clave = :area, email = :email, importe_min = :min,
                            importe_max = :max, orden = :orden, activo = :activo
                        WHERE id = :id
                        """)
                .param("id", id)
                .param("area", area)
                .param("email", email)
                .param("min", min)
                .param("max", max)
                .param("orden", peticion.orden() == null ? actual.orden() : peticion.orden())
                .param("activo", peticion.activo() == null ? actual.activo() : peticion.activo())
                .update();

        log.info("Aprobador {} actualizado en el area {}", email, area);
        return buscar(id);
    }

    /**
     * Sustituye a la persona conservando su posicion en la jerarquia.
     *
     * <p>Es la operacion habitual, no el alta: cuando alguien sale de vacaciones no se
     * elimina su regla y se crea otra —eso perderia su lugar en la cadena y dejaria al
     * suplente aprobando en un escalon distinto— sino que se cambia quien la ocupa.
     */
    @Transactional
    public Regla reemplazar(long id, String nuevoEmail) {
        Regla actual = buscar(id);
        String email = validarEmail(nuevoEmail);

        if (email.equalsIgnoreCase(actual.email())) {
            return actual;
        }
        if (existeSolape(actual.areaClave(), email, actual.importeMin(), actual.importeMax(), id)) {
            throw new ReglaNegocioException("email",
                    email + " ya aprueba en " + actual.areaClave() + " para ese tramo de importe");
        }

        jdbc.sql("UPDATE aprobador_regla SET email = :email WHERE id = :id")
                .param("email", email)
                .param("id", id)
                .update();

        log.info("Aprobador de {} en posicion {}: {} sustituido por {}",
                actual.areaClave(), actual.orden(), actual.email(), email);
        return buscar(id);
    }

    /**
     * Sube o baja un aprobador dentro de su area.
     *
     * <p>La posicion es la jerarquia (ver {@link AprobadoresService}), asi que esto no
     * reordena una tabla: cambia quien aprueba antes que quien.
     *
     * @param haciaMayorJerarquia mover hacia el final de la cadena
     */
    @Transactional
    public List<Regla> mover(long id, boolean haciaMayorJerarquia) {
        Regla regla = buscar(id);
        // Renumerar antes de intercambiar: dos reglas con el mismo `orden` harian que el
        // vecino elegido dependiera del capricho del planificador de la consulta.
        renumerar(regla.areaClave());

        Regla actual = buscar(id);
        Optional<Long> vecino = haciaMayorJerarquia
                ? jdbc.sql("""
                                SELECT id FROM aprobador_regla
                                WHERE area_clave = :area AND orden > :orden
                                ORDER BY orden ASC LIMIT 1
                                """)
                        .param("area", actual.areaClave()).param("orden", actual.orden())
                        .query(Long.class).optional()
                : jdbc.sql("""
                                SELECT id FROM aprobador_regla
                                WHERE area_clave = :area AND orden < :orden
                                ORDER BY orden DESC LIMIT 1
                                """)
                        .param("area", actual.areaClave()).param("orden", actual.orden())
                        .query(Long.class).optional();

        if (vecino.isEmpty()) {
            // Ya esta en un extremo. No es un error: el boton simplemente no tiene efecto.
            return listar();
        }

        Regla otra = buscar(vecino.get());
        fijarOrden(actual.id(), otra.orden());
        fijarOrden(otra.id(), actual.orden());

        log.info("Jerarquia en {}: {} pasa a la posicion {}",
                actual.areaClave(), actual.email(), otra.orden());
        return listar();
    }

    private void fijarOrden(long id, int orden) {
        jdbc.sql("UPDATE aprobador_regla SET orden = :orden WHERE id = :id")
                .param("orden", orden)
                .param("id", id)
                .update();
    }

    /** Deja el area con ordenes 1..N consecutivos, respetando la secuencia actual. */
    private void renumerar(String area) {
        jdbc.sql("""
                        UPDATE aprobador_regla r SET orden = n.fila
                        FROM (
                            SELECT id, ROW_NUMBER() OVER (ORDER BY orden, id) AS fila
                            FROM aprobador_regla WHERE area_clave = :area
                        ) n
                        WHERE r.id = n.id AND r.orden <> n.fila
                        """)
                .param("area", area)
                .update();
    }

    @Transactional
    public void eliminar(long id) {
        Regla regla = buscar(id);
        jdbc.sql("DELETE FROM aprobador_regla WHERE id = :id").param("id", id).update();
        log.info("Baja de aprobador {} en el area {}", regla.email(), regla.areaClave());
    }

    /**
     * Resuelve contra SharePoint los correos que aun no tienen identificador.
     *
     * <p>Es la comprobacion que faltaba: un correo mal escrito no da error al guardarlo,
     * simplemente desaparece de la cadena de aprobacion cuando llega una solicitud.
     *
     * @return las reglas que siguen sin poder resolverse
     */
    public List<Regla> verificar() {
        List<Regla> reglas = listar();
        for (Regla regla : reglas) {
            if (regla.activo() && regla.lookupId() == null) {
                spUsers.lookupId(regla.email());
            }
        }
        return listar().stream().filter(r -> r.activo() && r.lookupId() == null).toList();
    }

    // ---------------------------------------------------------------------------------

    private Regla buscar(long id) {
        return jdbc.sql("""
                        SELECT id, area_clave, email, importe_min, importe_max, orden, activo
                        FROM aprobador_regla WHERE id = :id
                        """)
                .param("id", id)
                .query((rs, n) -> new Regla(
                        rs.getLong("id"),
                        rs.getString("area_clave"),
                        rs.getString("email"),
                        rs.getBigDecimal("importe_min"),
                        rs.getBigDecimal("importe_max"),
                        rs.getInt("orden"),
                        rs.getBoolean("activo"),
                        spUsers.lookupIdCacheado(rs.getString("email")).orElse(null)))
                .optional()
                .orElseThrow(() -> new ReglaNegocioException("No existe la regla de aprobación " + id));
    }

    /** El area se contrasta con las que existen en la base, no con una lista en el codigo. */
    private String validarArea(String areaClave) {
        if (areaClave == null || areaClave.isBlank()) {
            throw new ReglaNegocioException("areaClave", "Debe indicar el área");
        }
        String area = areaClave.trim().toUpperCase(Locale.ROOT);
        Long cuantas = jdbc.sql("SELECT COUNT(*) FROM area WHERE clave_aprobacion = :area")
                .param("area", area)
                .query(Long.class)
                .single();
        if (cuantas == 0) {
            throw new ReglaNegocioException("areaClave", "El área '" + area + "' no existe");
        }
        return area;
    }

    private static String validarEmail(String email) {
        if (email == null || email.isBlank()) {
            throw new ReglaNegocioException("email", "Debe indicar el correo del aprobador");
        }
        String limpio = email.trim().toLowerCase(Locale.ROOT);
        if (!limpio.matches("^[\\w.+-]+@[\\w-]+(\\.[\\w-]+)+$")) {
            throw new ReglaNegocioException("email", "El correo no tiene un formato válido");
        }
        return limpio;
    }

    private static void validarTramo(BigDecimal min, BigDecimal max) {
        if (min == null || min.signum() < 0) {
            throw new ReglaNegocioException("importeMin", "El importe mínimo no puede ser negativo");
        }
        if (max != null && max.compareTo(min) <= 0) {
            throw new ReglaNegocioException("importeMax",
                    "El importe máximo debe ser mayor que el mínimo");
        }
    }

    /**
     * Detecta dos reglas de la misma persona y area cuyos tramos se pisan.
     *
     * <p>Un solape no rompe nada de forma visible —la cadena descarta duplicados— pero deja
     * la configuracion diciendo dos cosas a la vez sobre el mismo importe, y quien la lea
     * despues no sabra cual manda.
     */
    private boolean existeSolape(String area, String email, BigDecimal min, BigDecimal max, Long excluir) {
        // Los CAST no son adorno: un parametro que solo aparece dentro de un `IS NULL` no le
        // da a Postgres ninguna pista sobre su tipo, y responde 'could not determine data
        // type of parameter'. Al dar de alta, `excluir` y `max` llegan nulos casi siempre.
        Long cuantas = jdbc.sql("""
                        SELECT COUNT(*) FROM aprobador_regla
                        WHERE area_clave = :area AND LOWER(email) = :email
                          AND (CAST(:excluir AS BIGINT) IS NULL OR id <> CAST(:excluir AS BIGINT))
                          AND (CAST(:max AS NUMERIC) IS NULL OR importe_min < CAST(:max AS NUMERIC))
                          AND (importe_max IS NULL OR importe_max > CAST(:min AS NUMERIC))
                        """)
                .param("area", area)
                .param("email", email)
                .param("excluir", excluir)
                .param("min", min)
                .param("max", max)
                .query(Long.class)
                .single();
        return cuantas > 0;
    }

    private int siguienteOrden(String area) {
        Integer maximo = jdbc.sql("SELECT COALESCE(MAX(orden), 0) FROM aprobador_regla WHERE area_clave = :area")
                .param("area", area)
                .query(Integer.class)
                .single();
        return maximo + 1;
    }
}
