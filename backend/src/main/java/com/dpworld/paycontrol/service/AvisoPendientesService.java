package com.dpworld.paycontrol.service;

import com.dpworld.paycontrol.config.PaycontrolProperties;
import com.dpworld.paycontrol.repo.CatalogoRepository;
import com.dpworld.paycontrol.security.AuditService;
import com.dpworld.paycontrol.security.AuthenticatedUser;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.IsoFields;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * Avisos de pendientes por rendir y pregunta de pago (fase 3, puntos 5 y 6).
 *
 * <p>Tres envios, decididos el 23/09/2026:
 * <ul>
 *   <li><b>Resumen semanal</b>, los lunes: un solo correo por persona con todo lo que tiene por
 *       rendir y lo que tiene con el pago por confirmar. Un correo por anticipo serian decenas por
 *       persona; nadie los leeria.</li>
 *   <li><b>Recordatorio a 3 dias</b> del fin de la gracia y <b>otro el dia que vence</b>, por
 *       anticipo: son los momentos en que un aviso todavia sirve para algo.</li>
 *   <li><b>Resumen para administradores</b>: el general ve todo; el de area, lo suyo.</li>
 * </ul>
 *
 * <p>La pregunta de pago va dentro de esos mismos correos, no en otros aparte. Sin respuesta en 5
 * dias desde la primera vez que se pregunto, el anticipo se da por pagado.
 *
 * <p>Nada sale a nadie real hasta que el administrador lo activa. En modo PRUEBA los envios
 * programados no hacen nada y la prueba manual llega solo a quien la pide; y el reloj de los 5
 * dias no arranca, porque darse por pagados 217 anticipos sin haber preguntado a nadie seria un
 * error dificil de ver y de deshacer.
 */
@Service
public class AvisoPendientesService {

    private static final Logger log = LoggerFactory.getLogger(AvisoPendientesService.class);
    private static final ZoneId LIMA = ZoneId.of("America/Lima");

    /** Dias antes del fin de la gracia en que sale el recordatorio. */
    static final int AVISO_PREVIO_DIAS = 3;
    /** Dias sin respuesta tras los que un pago se da por hecho. */
    static final int DIAS_PARA_SUPONER_PAGO = 5;

    public enum Modo { PRUEBA, ACTIVO, APAGADO }

    /** Un anticipo tal como aparece en un aviso. */
    public record Item(long spId, String codigo, String beneficiario, String moneda, BigDecimal importe,
                       int dias, String situacion, String areaGeneral) {

        public boolean porConfirmar() {
            return SituacionService.PAGO_POR_CONFIRMAR.equals(situacion);
        }
    }

    /** Lo que recibe una persona. */
    public record Destinatario(String email, String nombre, List<Item> items) {

        public long porRendir() {
            return items.stream().filter(i -> !i.porConfirmar()).count();
        }

        public long vencidos(int gracia) {
            return items.stream().filter(i -> !i.porConfirmar() && i.dias() > gracia).count();
        }

        public long porConfirmar() {
            return items.stream().filter(Item::porConfirmar).count();
        }
    }

    public record Resultado(Modo modo, int correos, int destinatarios, int anticipos, List<String> notas) {
    }

    /**
     * Lo recopilado, visto de tres maneras.
     *
     * @param personas       una entrada por persona, con todo lo suyo sin repetir: a quien se le escribe
     * @param porEjecutivo   por el ejecutivo a cuyo nombre se pidio, para el resumen de administracion
     * @param porRegistrador por quien lo registro, para el resumen de administracion
     */
    public record Recopilacion(Map<String, Destinatario> personas, List<Destinatario> porEjecutivo,
                               List<Destinatario> porRegistrador) {
    }

    /** Lo que ve una persona al entrar en la aplicacion. */
    public record Mios(int porRendir, int vencidos, int porVencer, int porConfirmar, int diasGracia) {
    }

    private final JdbcClient jdbc;
    private final CorreoService correos;
    private final IdentidadService identidad;
    private final CatalogoRepository catalogos;
    private final AuditService audit;
    private final PaycontrolProperties props;

    public AvisoPendientesService(JdbcClient jdbc, CorreoService correos, IdentidadService identidad,
                                  CatalogoRepository catalogos, AuditService audit, PaycontrolProperties props) {
        this.jdbc = jdbc;
        this.correos = correos;
        this.identidad = identidad;
        this.catalogos = catalogos;
        this.audit = audit;
        this.props = props;
    }

    // ---------------------------------------------------------------------------------
    // Modo
    // ---------------------------------------------------------------------------------

    public Modo modo() {
        return jdbc.sql("SELECT valor FROM aviso_config WHERE clave = 'modo'")
                .query(String.class).optional()
                .map(v -> Modo.valueOf(v.trim().toUpperCase(Locale.ROOT)))
                .orElse(Modo.PRUEBA);
    }

    /**
     * Cambia el modo. Al pasar a ACTIVO se manda en el acto el primer resumen: la pregunta por los
     * pagos sin constancia se hace ya, no el lunes siguiente.
     */
    public Resultado cambiarModo(Modo nuevo, AuthenticatedUser admin) {
        Modo anterior = modo();
        jdbc.sql("""
                        UPDATE aviso_config SET valor = :valor, actualizado_por = :por, actualizado_en = NOW()
                        WHERE clave = 'modo'
                        """)
                .param("valor", nuevo.name())
                .param("por", admin.email())
                .update();
        audit.ok(admin.email(), "AVISOS_MODO", "avisos/modo", Map.of("de", anterior.name(), "a", nuevo.name()));
        log.info("Avisos de pendientes: {} -> {} por {}", anterior, nuevo, admin.email());
        if (nuevo == Modo.ACTIVO && anterior != Modo.ACTIVO) {
            return enviarResumenSemanal();
        }
        return new Resultado(nuevo, 0, 0, 0, List.of());
    }

    // ---------------------------------------------------------------------------------
    // Envios programados (solo en ACTIVO)
    // ---------------------------------------------------------------------------------

    public Resultado enviarResumenSemanal() {
        if (modo() != Modo.ACTIVO) {
            return new Resultado(modo(), 0, 0, 0, List.of("Los avisos no están activos"));
        }
        String semana = semanaActual();
        int gracia = props.rules().diasGraciaRendicion();
        Recopilacion todo = recopilar(List.of());
        Map<String, Destinatario> personas = todo.personas();
        int enviados = 0;
        int anticipos = 0;
        List<String> notas = new ArrayList<>();

        for (Destinatario d : personas.values()) {
            if (yaEnviado(d.email(), "RESUMEN", semana, Modo.ACTIVO)) {
                continue;
            }
            try {
                correos.resumenPendientes(d.email(), d, gracia, null);
                anotarEnvio(d.email(), "RESUMEN", semana, Modo.ACTIVO, d.items().size());
                preguntarPago(d.items());
                enviados++;
                anticipos += d.items().size();
            } catch (Exception e) {
                notas.add(d.email() + ": " + e.getMessage());
                log.warn("No se pudo enviar el resumen a {}: {}", d.email(), e.getMessage());
            }
        }
        enviados += enviarResumenesAdministradores(todo, semana, Modo.ACTIVO, null);
        log.info("Resumen semanal {}: {} correos, {} personas, {} anticipos", semana, enviados, personas.size(), anticipos);
        return new Resultado(Modo.ACTIVO, enviados, personas.size(), anticipos, notas);
    }

    /** Recordatorio a 3 dias del fin de la gracia y el dia que vence. */
    public Resultado enviarRecordatorios() {
        if (modo() != Modo.ACTIVO) {
            return new Resultado(modo(), 0, 0, 0, List.of());
        }
        int gracia = props.rules().diasGraciaRendicion();
        int enviados = 0;
        for (boolean venceHoy : List.of(false, true)) {
            int dias = venceHoy ? gracia : gracia - AVISO_PREVIO_DIAS;
            String tipo = venceHoy ? "VENCE_HOY" : "POR_VENCER";
            for (Destinatario d : recopilar(List.of(dias)).personas().values()) {
                List<Item> nuevos = d.items().stream()
                        .filter(i -> !i.porConfirmar())
                        .filter(i -> !yaEnviado(d.email(), tipo, String.valueOf(i.spId()), Modo.ACTIVO))
                        .toList();
                if (nuevos.isEmpty()) {
                    continue;
                }
                try {
                    correos.recordatorioVencimiento(d.email(), new Destinatario(d.email(), d.nombre(), nuevos),
                            venceHoy, gracia, null);
                    nuevos.forEach(i -> anotarEnvio(d.email(), tipo, String.valueOf(i.spId()), Modo.ACTIVO, 1));
                    enviados++;
                } catch (Exception e) {
                    log.warn("No se pudo enviar el recordatorio a {}: {}", d.email(), e.getMessage());
                }
            }
        }
        if (enviados > 0) {
            log.info("Recordatorios de vencimiento enviados: {}", enviados);
        }
        return new Resultado(Modo.ACTIVO, enviados, 0, 0, List.of());
    }

    /**
     * Da por pagado lo que lleva 5 dias preguntado sin respuesta. Solo cuenta desde una pregunta
     * hecha de verdad (modo ACTIVO): la prueba no arranca el reloj.
     */
    public int suponerPagos() {
        if (modo() != Modo.ACTIVO) {
            return 0;
        }
        int supuestos = jdbc.sql("""
                        INSERT INTO confirmacion_pago (anticipo_sp_id, tipo, nota)
                        SELECT p.anticipo_sp_id, 'SUPUESTO',
                               'Sin respuesta ' || :dias || ' días después de preguntar (desde '
                               || to_char(p.preguntado_en AT TIME ZONE 'America/Lima', 'DD/MM/YYYY') || ')'
                        FROM pregunta_pago p
                        JOIN v_situacion_anticipo s ON s.sp_id = p.anticipo_sp_id
                        WHERE s.situacion = 'PAGO_POR_CONFIRMAR'
                          AND p.preguntado_en <= NOW() - make_interval(days => :dias)
                        ON CONFLICT (anticipo_sp_id) DO NOTHING
                        """)
                .param("dias", DIAS_PARA_SUPONER_PAGO)
                .update();
        if (supuestos > 0) {
            log.info("Pagos dados por hechos tras {} días sin respuesta: {}", DIAS_PARA_SUPONER_PAGO, supuestos);
        }
        return supuestos;
    }

    // ---------------------------------------------------------------------------------
    // Prueba: todo llega al administrador que la pide
    // ---------------------------------------------------------------------------------

    /**
     * Prepara todos los envios de esta semana sin mandar ninguno a su destinatario.
     *
     * <p>Al administrador le llegan: un resumen con cada destinatario y lo que recibiria, y un
     * ejemplo real de cada tipo de correo —el de quien mas pendientes tiene, el de quien tiene
     * pagos por confirmar y el de administrador—. Con {@code completa}, todos los correos.
     */
    public Resultado enviarPrueba(AuthenticatedUser admin, boolean completa) {
        int gracia = props.rules().diasGraciaRendicion();
        String destino = admin.email();
        Recopilacion todo = recopilar(List.of());
        Map<String, Destinatario> personas = todo.personas();
        int enviados = 0;

        List<Destinatario> muestra = new ArrayList<>();
        if (completa) {
            muestra.addAll(personas.values());
        } else {
            personas.values().stream().max(Comparator.comparingLong(Destinatario::porRendir)).ifPresent(muestra::add);
            personas.values().stream().filter(d -> d.porConfirmar() > 0)
                    .max(Comparator.comparingLong(Destinatario::porConfirmar))
                    .filter(d -> !muestra.contains(d)).ifPresent(muestra::add);
        }
        for (Destinatario d : muestra) {
            correos.resumenPendientes(destino, d, gracia, d.email());
            enviados++;
        }
        enviados += enviarResumenesAdministradores(todo, semanaActual(), Modo.PRUEBA, destino);

        correos.resumenDeLaPrueba(destino, new ArrayList<>(personas.values()), gracia, completa);
        enviados++;

        anotarEnvio(destino, "RESUMEN", semanaActual() + "-prueba-" + Instant.now().getEpochSecond(),
                Modo.PRUEBA, personas.values().stream().mapToInt(x -> x.items().size()).sum());
        audit.ok(admin.email(), "AVISOS_PRUEBA", "avisos/prueba", Map.of("correos", enviados, "completa", completa));
        log.info("Prueba de avisos: {} correos a {} ({} destinatarios reales)", enviados, destino, personas.size());
        return new Resultado(Modo.PRUEBA, enviados, personas.size(),
                personas.values().stream().mapToInt(x -> x.items().size()).sum(), List.of());
    }

    // ---------------------------------------------------------------------------------
    // Lo que ve cada uno al entrar
    // ---------------------------------------------------------------------------------

    public Mios misAvisos(AuthenticatedUser usuario) {
        int gracia = props.rules().diasGraciaRendicion();
        List<String> nombres = identidad.nombresParaConsulta(usuario.email());
        record Cuenta(int porRendir, int vencidos, int porVencer, int porConfirmar) {
        }
        Cuenta c = jdbc.sql("""
                        SELECT COUNT(*) FILTER (WHERE s.situacion = 'PENDIENTE_FACTURA') AS por_rendir,
                               COUNT(*) FILTER (WHERE s.situacion = 'PENDIENTE_FACTURA'
                                                AND a.fecha < NOW() - make_interval(days => :gracia)) AS vencidos,
                               COUNT(*) FILTER (WHERE s.situacion = 'PENDIENTE_FACTURA'
                                                AND a.fecha >= NOW() - make_interval(days => :gracia)
                                                AND a.fecha < NOW() - make_interval(days => :previo)) AS por_vencer,
                               COUNT(*) FILTER (WHERE s.situacion = 'PAGO_POR_CONFIRMAR') AS por_confirmar
                        FROM anticipo a
                        JOIN v_situacion_anticipo s ON s.sp_id = a.sp_id
                        WHERE (LOWER(a.email_usuario) = LOWER(:email) OR LOWER(a.solicitante) IN (:nombres))
                          AND NOT (s.situacion = 'PENDIENTE_FACTURA' AND EXISTS (
                                   SELECT 1 FROM justificacion j
                                   WHERE j.anticipo_sp_id = a.sp_id AND j.estado = 'ACEPTADA'))
                        """)
                .param("gracia", gracia)
                .param("previo", gracia - AVISO_PREVIO_DIAS)
                .param("email", usuario.email())
                .param("nombres", nombres)
                .query((rs, n) -> new Cuenta(rs.getInt("por_rendir"), rs.getInt("vencidos"),
                        rs.getInt("por_vencer"), rs.getInt("por_confirmar")))
                .single();
        return new Mios(c.porRendir(), c.vencidos(), c.porVencer(), c.porConfirmar(), gracia);
    }

    // ---------------------------------------------------------------------------------
    // Recopilacion
    // ---------------------------------------------------------------------------------

    /**
     * Cada persona con lo suyo: lo que registro y lo que se pidio a su nombre como ejecutivo.
     *
     * <h2>Una persona, dos correos</h2>
     *
     * Microsoft da a cada persona dos direcciones que llegan al mismo buzon: la de inicio de sesion
     * ({@code fpoma@pe.dpworld.com}, la que registra anticipos) y la de correo
     * ({@code Fray.Poma@dpworld.com}, la del catalogo de ejecutivos). Tomadas como distintas, quien
     * registra y ademas es ejecutivo recibiria dos resumenes. Se unen con {@code persona_alias}, que
     * ya las tiene casadas y verificadas contra Graph, y se escribe a la de correo.
     *
     * <p>El correo del ejecutivo sale del catalogo de ejecutivos, por su nombre. Si no esta, el
     * aviso le llega solo a quien lo registro: mejor eso que adivinar una direccion.
     *
     * @param soloConDias si no esta vacio, solo los anticipos con exactamente esa antiguedad
     */
    Recopilacion recopilar(List<Integer> soloConDias) {
        Map<String, String> aCorreo = new LinkedHashMap<>();
        Map<String, String> nombrePorCorreo = new LinkedHashMap<>();
        jdbc.sql("SELECT LOWER(email_login) AS login, LOWER(email_claims) AS correo, nombre FROM persona_alias WHERE verificado")
                .query((rs, n) -> {
                    String login = rs.getString("login");
                    String correo = rs.getString("correo");
                    if (login != null && correo != null) {
                        aCorreo.put(login, correo);
                        aCorreo.put(correo, correo);
                        if (rs.getString("nombre") != null) {
                            nombrePorCorreo.put(correo, rs.getString("nombre"));
                        }
                    }
                    return login;
                }).list();

        StringBuilder sql = new StringBuilder("""
                SELECT a.sp_id, a.codigo_anticipo, a.razon_social, a.moneda, a.importe, a.area_general,
                       (CURRENT_DATE - (a.fecha AT TIME ZONE 'America/Lima')::date) AS dias,
                       s.situacion,
                       LOWER(TRIM(a.email_usuario)) AS registrador,
                       LOWER(TRIM(e.email)) AS ejecutivo_email,
                       TRIM(a.solicitante) AS ejecutivo_nombre
                FROM anticipo a
                JOIN v_situacion_anticipo s ON s.sp_id = a.sp_id
                LEFT JOIN LATERAL (
                    SELECT ej.email FROM ejecutivo ej
                    WHERE LOWER(TRIM(ej.nombre)) = LOWER(TRIM(a.solicitante)) AND ej.activo AND ej.email IS NOT NULL
                    LIMIT 1) e ON TRUE
                WHERE s.situacion IN ('PENDIENTE_FACTURA', 'PAGO_POR_CONFIRMAR')
                  AND NOT (s.situacion = 'PENDIENTE_FACTURA' AND EXISTS (
                           SELECT 1 FROM justificacion j
                           WHERE j.anticipo_sp_id = a.sp_id AND j.estado = 'ACEPTADA'))
                """);
        if (!soloConDias.isEmpty()) {
            sql.append(" AND (CURRENT_DATE - (a.fecha AT TIME ZONE 'America/Lima')::date) IN (:dias)");
        }
        sql.append(" ORDER BY a.fecha");
        var consulta = jdbc.sql(sql.toString());
        if (!soloConDias.isEmpty()) {
            consulta = consulta.param("dias", soloConDias);
        }

        Map<String, Map<Long, Item>> porPersona = new LinkedHashMap<>();
        Map<String, List<Item>> porEjecutivo = new LinkedHashMap<>();
        Map<String, String> correoDeEjecutivo = new LinkedHashMap<>();
        Map<String, List<Item>> porRegistrador = new LinkedHashMap<>();

        consulta.query((rs, n) -> {
            Item item = new Item(rs.getLong("sp_id"), rs.getString("codigo_anticipo"), rs.getString("razon_social"),
                    rs.getString("moneda"), rs.getBigDecimal("importe"), rs.getInt("dias"),
                    rs.getString("situacion"), rs.getString("area_general"));

            String cuenta = rs.getString("registrador");
            String registrador = canonico(cuenta, aCorreo);
            String ejecutivo = canonico(rs.getString("ejecutivo_email"), aCorreo);
            String nombreEjecutivo = rs.getString("ejecutivo_nombre");

            if (registrador != null) {
                porPersona.computeIfAbsent(registrador, k -> new LinkedHashMap<>()).put(item.spId(), item);
                // En administracion el usuario se ve con la cuenta con la que entra, no con su buzon.
                porRegistrador.computeIfAbsent(cuenta, k -> new ArrayList<>()).add(item);
            }
            if (ejecutivo != null) {
                porPersona.computeIfAbsent(ejecutivo, k -> new LinkedHashMap<>()).put(item.spId(), item);
                if (nombreEjecutivo != null) {
                    nombrePorCorreo.putIfAbsent(ejecutivo, nombreEjecutivo);
                }
            }
            // Por ejecutivo se agrupa por su nombre, tenga o no correo: en el resumen de
            // administracion tambien cuenta quien no puede recibir el aviso.
            String clave = nombreEjecutivo == null || nombreEjecutivo.isBlank() ? "(sin ejecutivo)" : nombreEjecutivo;
            porEjecutivo.computeIfAbsent(clave, k -> new ArrayList<>()).add(item);
            if (ejecutivo != null) {
                correoDeEjecutivo.putIfAbsent(clave, ejecutivo);
            }
            return item;
        }).list();

        Map<String, Destinatario> personas = new LinkedHashMap<>();
        porPersona.forEach((correo, items) -> personas.put(correo,
                new Destinatario(correo, nombrePorCorreo.getOrDefault(correo, correo), new ArrayList<>(items.values()))));

        List<Destinatario> ejecutivos = new ArrayList<>();
        porEjecutivo.forEach((nombre, items) ->
                ejecutivos.add(new Destinatario(correoDeEjecutivo.getOrDefault(nombre, ""), nombre, items)));

        List<Destinatario> registradores = new ArrayList<>();
        porRegistrador.forEach((cuenta, items) -> registradores.add(new Destinatario(cuenta,
                nombrePorCorreo.getOrDefault(canonico(cuenta, aCorreo), cuenta), items)));

        return new Recopilacion(personas, ejecutivos, registradores);
    }

    /** Lo que cada persona recibe; atajo para quien no necesita las vistas de administracion. */
    Map<String, Destinatario> destinatarios(List<Integer> soloConDias) {
        return recopilar(soloConDias).personas();
    }

    /** La direccion de correo de una persona, sea cual sea de sus dos direcciones la que se tenga. */
    private static String canonico(String direccion, Map<String, String> aCorreo) {
        if (direccion == null || !direccion.contains("@")) {
            return null;
        }
        String d = direccion.trim().toLowerCase(Locale.ROOT);
        return aCorreo.getOrDefault(d, d);
    }

    /** Resumenes de administrador: el general ve todo, el de area lo suyo. */
    private int enviarResumenesAdministradores(Recopilacion todo, String semana, Modo modo, String destinoPrueba) {
        int gracia = props.rules().diasGraciaRendicion();
        int enviados = 0;

        Set<String> generales = new LinkedHashSet<>();
        identidad.listarAdminsGenerales().forEach(a -> generales.add(a.email().toLowerCase(Locale.ROOT)));
        for (String admin : generales) {
            if (destinoPrueba == null && yaEnviado(admin, "RESUMEN_ADMIN", semana, modo)) {
                continue;
            }
            correos.resumenAdministrador(destinoPrueba == null ? admin : destinoPrueba, todo.porEjecutivo(),
                    todo.porRegistrador(), gracia, "Todas las áreas", destinoPrueba == null ? null : admin);
            if (destinoPrueba == null) {
                anotarEnvio(admin, "RESUMEN_ADMIN", semana, modo, todo.porEjecutivo().size());
            }
            enviados++;
            if (destinoPrueba != null) {
                break;  // en la prueba basta un ejemplo
            }
        }

        for (IdentidadService.AdminDeArea a : identidad.listarAdminsDeArea()) {
            if (!a.activo() || generales.contains(a.email().toLowerCase(Locale.ROOT))) {
                continue;
            }
            String etiqueta = catalogos.areaGeneral(a.areaClave()).map(CatalogoRepository.AreaGeneral::etiqueta)
                    .orElse(a.areaClave());
            List<Destinatario> ejecutivos = deArea(todo.porEjecutivo(), etiqueta);
            List<Destinatario> registradores = deArea(todo.porRegistrador(), etiqueta);
            if (ejecutivos.isEmpty() || (destinoPrueba == null && yaEnviado(a.email(), "RESUMEN_ADMIN", semana, modo))) {
                continue;
            }
            correos.resumenAdministrador(destinoPrueba == null ? a.email() : destinoPrueba, ejecutivos, registradores,
                    gracia, etiqueta, destinoPrueba == null ? null : a.email());
            if (destinoPrueba == null) {
                anotarEnvio(a.email(), "RESUMEN_ADMIN", semana, modo, ejecutivos.size());
            }
            enviados++;
        }
        return enviados;
    }

    private static List<Destinatario> deArea(List<Destinatario> lista, String etiqueta) {
        List<Destinatario> resultado = new ArrayList<>();
        for (Destinatario d : lista) {
            List<Item> suyos = d.items().stream()
                    .filter(i -> etiqueta.equalsIgnoreCase(String.valueOf(i.areaGeneral()))).toList();
            if (!suyos.isEmpty()) {
                resultado.add(new Destinatario(d.email(), d.nombre(), suyos));
            }
        }
        return resultado;
    }

    private void preguntarPago(List<Item> items) {
        for (Item i : items) {
            if (!i.porConfirmar()) {
                continue;
            }
            jdbc.sql("""
                            INSERT INTO pregunta_pago (anticipo_sp_id) VALUES (:id)
                            ON CONFLICT (anticipo_sp_id) DO UPDATE
                            SET ultima_vez = NOW(), veces = pregunta_pago.veces + 1
                            """)
                    .param("id", i.spId())
                    .update();
        }
    }

    private boolean yaEnviado(String destinatario, String tipo, String clave, Modo modo) {
        return jdbc.sql("""
                        SELECT COUNT(*) FROM aviso_enviado
                        WHERE destinatario = :d AND tipo = :t AND clave = :c AND modo = :m
                        """)
                .param("d", destinatario).param("t", tipo).param("c", clave).param("m", modo.name())
                .query(Integer.class).single() > 0;
    }

    private void anotarEnvio(String destinatario, String tipo, String clave, Modo modo, int anticipos) {
        jdbc.sql("""
                        INSERT INTO aviso_enviado (destinatario, tipo, clave, modo, anticipos)
                        VALUES (:d, :t, :c, :m, :n)
                        ON CONFLICT (destinatario, tipo, clave, modo) DO NOTHING
                        """)
                .param("d", destinatario).param("t", tipo).param("c", clave).param("m", modo.name())
                .param("n", anticipos)
                .update();
    }

    private static String semanaActual() {
        LocalDate hoy = LocalDate.now(LIMA);
        return hoy.get(IsoFields.WEEK_BASED_YEAR) + "-W" + String.format("%02d", hoy.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR));
    }
}
