package com.dpworld.paycontrol.service;

import com.dpworld.paycontrol.config.PaycontrolProperties;
import com.dpworld.paycontrol.security.AuthenticatedUser;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * Tablero de pendientes por rendir, para jefaturas.
 *
 * <p>Responde a una sola pregunta —quien tiene anticipos sin factura y por cuanto— porque es la
 * que se hace quien lo abre. Todo lo demas ya esta en Historial; anadir aqui filtros, series de
 * tiempo o tasas convertiria en una consulta lo que debe leerse de un vistazo.
 *
 * <p>Usa <b>la misma definicion de pendiente</b> que la regla de bloqueo
 * ({@link BloqueoService}): sin factura, pasado el periodo de gracia, no anulado ni aplicado, sin
 * justificacion aceptada y despues de la fecha de corte. Si el tablero contara de otra manera,
 * jefatura y sistema discutirian sobre numeros distintos y ninguno estaria equivocado.
 *
 * <p>Los importes <b>no se suman entre monedas</b>. Hay soles y dolares en la misma lista y un
 * total mezclado no significa nada; cada moneda va por separado.
 */
@Service
public class TableroService {

    private final JdbcClient jdbc;
    private final PaycontrolProperties props;
    private final IdentidadService identidad;
    private final com.dpworld.paycontrol.repo.CatalogoRepository catalogos;

    public TableroService(JdbcClient jdbc, PaycontrolProperties props, IdentidadService identidad,
                          com.dpworld.paycontrol.repo.CatalogoRepository catalogos) {
        this.jdbc = jdbc;
        this.props = props;
        this.identidad = identidad;
        this.catalogos = catalogos;
    }

    /** Como se agrupa: por el ejecutivo a cuyo nombre se pidio, o por quien lo registro. */
    public enum Agrupacion { EJECUTIVO, REGISTRADOR }

    /**
     * Que se cuenta.
     *
     * <p>La regla de bloqueo no mira lo anterior a la fecha de corte —la amnistia existe porque
     * aplicarla al historico habria bloqueado a 38 de 44 usuarios el primer dia—, pero una
     * jefatura si quiere ver esa deuda: son 1 417 anticipos frente a 568 (medido el 21/09/2026).
     * Ocultarla daria una foto tranquilizadora y falsa, asi que el tablero ensena todo por
     * defecto y deja mirar aparte lo que de verdad bloquea.
     */
    public enum Ambito { TODO, BLOQUEANTE }

    /**
     * @param montos   importe pendiente por moneda
     * @param diasMasAntiguo antiguedad del pendiente mas viejo de esa persona
     */
    public record Fila(String persona, int anticipos, Map<String, BigDecimal> montos, int diasMasAntiguo) {
    }

    /**
     * @param totalPorMoneda importe pendiente de toda la vista, por moneda
     * @param areas          areas incluidas; vacio significa todas
     */
    public record Tablero(Agrupacion agrupacion, Ambito ambito, List<Fila> filas, int personas,
                          int anticipos, Map<String, BigDecimal> totalPorMoneda, List<String> areas,
                          Instant calculadoEn, int diasGracia, java.time.LocalDate fechaCorte) {
    }

    public Tablero pendientes(Agrupacion agrupacion, Ambito ambito, AuthenticatedUser usuario) {
        List<String> areas = areasVisibles(usuario);
        String columna = agrupacion == Agrupacion.REGISTRADOR ? "a.email_usuario" : "a.solicitante";

        StringBuilder sql = new StringBuilder("""
                SELECT COALESCE(NULLIF(TRIM(%s), ''), '(sin dato)') AS persona,
                       COALESCE(a.moneda, '—') AS moneda,
                       COUNT(*) AS anticipos,
                       COALESCE(SUM(a.importe), 0) AS monto,
                       MIN(a.fecha) AS mas_antiguo
                FROM anticipo a
                WHERE a.factura_subida = FALSE
                  AND a.fecha < :limite
                  AND (a.estado IS NULL OR a.estado NOT IN ('Anulado', 'Aplicado'))
                  AND NOT EXISTS (SELECT 1 FROM justificacion j
                                  WHERE j.anticipo_sp_id = a.sp_id AND j.estado = 'ACEPTADA')
                """.formatted(columna));
        if (ambito == Ambito.BLOQUEANTE) {
            sql.append(" AND a.fecha >= :corte");
        }
        if (!areas.isEmpty()) {
            sql.append(" AND a.area_general IN (:areas)");
        }
        sql.append(" GROUP BY persona, moneda");

        var consulta = jdbc.sql(sql.toString())
                .param("limite", java.sql.Timestamp.from(limiteGracia()));
        if (ambito == Ambito.BLOQUEANTE) {
            consulta = consulta.param("corte", java.sql.Timestamp.from(corte()));
        }
        if (!areas.isEmpty()) {
            consulta = consulta.param("areas", areas);
        }

        record Bruto(String persona, String moneda, int anticipos, BigDecimal monto, Instant masAntiguo) {
        }
        List<Bruto> brutos = consulta.query((rs, n) -> new Bruto(
                rs.getString("persona"), rs.getString("moneda"), rs.getInt("anticipos"),
                rs.getBigDecimal("monto"), rs.getTimestamp("mas_antiguo").toInstant())).list();

        Map<String, List<Bruto>> porPersona = new LinkedHashMap<>();
        brutos.forEach(b -> porPersona.computeIfAbsent(b.persona(), k -> new ArrayList<>()).add(b));

        Map<String, BigDecimal> totales = new LinkedHashMap<>();
        List<Fila> filas = new ArrayList<>();
        int anticipos = 0;
        Instant ahora = Instant.now();

        for (Map.Entry<String, List<Bruto>> e : porPersona.entrySet()) {
            Map<String, BigDecimal> montos = new LinkedHashMap<>();
            int cuenta = 0;
            Instant masAntiguo = ahora;
            for (Bruto b : e.getValue()) {
                montos.merge(b.moneda(), b.monto(), BigDecimal::add);
                totales.merge(b.moneda(), b.monto(), BigDecimal::add);
                cuenta += b.anticipos();
                if (b.masAntiguo().isBefore(masAntiguo)) {
                    masAntiguo = b.masAntiguo();
                }
            }
            anticipos += cuenta;
            filas.add(new Fila(e.getKey(), cuenta, montos,
                    (int) ChronoUnit.DAYS.between(masAntiguo, ahora)));
        }

        // De mayor a menor por lo que de verdad pesa: primero el importe de la moneda dominante,
        // y a igualdad, por numero de anticipos.
        String dominante = monedaDominante(totales);
        filas.sort((x, y) -> {
            int porMonto = monto(y, dominante).compareTo(monto(x, dominante));
            return porMonto != 0 ? porMonto : Integer.compare(y.anticipos(), x.anticipos());
        });

        return new Tablero(agrupacion, ambito, filas, filas.size(), anticipos, totales, areas, ahora,
                props.rules().diasGraciaRendicion(), props.rules().fechaCorteRendicion());
    }

    /**
     * Areas que puede ver quien mira: todas si es administrador general o tiene el rol; las suyas
     * si administra areas.
     *
     * <p>El administrador de area se guarda por clave y el anticipo por etiqueta, asi que hay que
     * traducir: comparar las dos cadenas tal cual no casaria nunca y el tablero saldria vacio sin
     * decir por que.
     */
    private List<String> areasVisibles(AuthenticatedUser usuario) {
        if (usuario.isAdmin() || usuario.roles().contains(AuthenticatedUser.Role.TABLERO)) {
            return List.of();
        }
        List<String> etiquetas = new ArrayList<>();
        for (String clave : identidad.areasAdministradas(usuario.email())) {
            catalogos.areaGeneral(clave).ifPresent(a -> etiquetas.add(a.etiqueta()));
        }
        if (etiquetas.isEmpty()) {
            throw new ReglaNegocioException("No tiene acceso al tablero de pendientes");
        }
        return etiquetas;
    }

    private static BigDecimal monto(Fila fila, String moneda) {
        return fila.montos().getOrDefault(moneda, BigDecimal.ZERO);
    }

    private static String monedaDominante(Map<String, BigDecimal> totales) {
        return totales.entrySet().stream()
                .max(Map.Entry.comparingByValue())
                .map(Map.Entry::getKey)
                .orElse("US$");
    }

    /** Un anticipo no cuenta hasta pasado el periodo de gracia. */
    private Instant limiteGracia() {
        return Instant.now().minus(props.rules().diasGraciaRendicion(), ChronoUnit.DAYS);
    }

    /** Amnistia: lo anterior a la fecha de corte no se contabiliza. */
    private Instant corte() {
        java.time.LocalDate fecha = props.rules().fechaCorteRendicion();
        return fecha == null ? Instant.EPOCH
                : fecha.atStartOfDay(java.time.ZoneId.of(props.rules().zonaHoraria())).toInstant();
    }
}
