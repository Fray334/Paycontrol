package com.dpworld.paycontrol.service;

import com.dpworld.paycontrol.config.PaycontrolProperties;
import com.dpworld.paycontrol.repo.CatalogoRepository;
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
 * <p>Responde a una pregunta —quien tiene anticipos sin cerrar y en que punto— y por eso no tiene
 * filtros ni series de tiempo: quien lo abre necesita leerlo en tres segundos, y el detalle ya
 * esta en Historial.
 *
 * <p>Cuenta con la vista {@code v_situacion_anticipo}, la misma que decide el bloqueo. La primera
 * version miraba la bandera {@code factura_subida}, y como 365 anticipos ya rendidos la tienen en
 * false, ponia a la cabeza a quien tenia todo cerrado (22/09/2026).
 *
 * <p>Por persona hay dos tramos que sumados dan lo pendiente por cerrar:
 * <ul>
 *   <li><b>Pendiente de factura</b>: pagado y sin rendir, o devuelto con «En revision». Es lo que
 *       depende de esa persona y lo que bloquea.</li>
 *   <li><b>Enviado a costos</b>: ya rindio; falta que Costos, Mesa de Partes y Contabilidad cierren.</li>
 * </ul>
 * Aparte se cuenta lo que tiene el pago <b>por confirmar</b>, que aun no es exigible.
 *
 * <p>Los importes no se suman entre monedas: hay soles y dolares, y un total mezclado no
 * significaria nada.
 */
@Service
public class TableroService {

    private final JdbcClient jdbc;
    private final PaycontrolProperties props;
    private final IdentidadService identidad;
    private final CatalogoRepository catalogos;

    public TableroService(JdbcClient jdbc, PaycontrolProperties props, IdentidadService identidad,
                          CatalogoRepository catalogos) {
        this.jdbc = jdbc;
        this.props = props;
        this.identidad = identidad;
        this.catalogos = catalogos;
    }

    /** Como se agrupa: por el ejecutivo a cuyo nombre se pidio, o por quien lo registro. */
    public enum Agrupacion { EJECUTIVO, REGISTRADOR }

    /** Un tramo: cuantos anticipos y cuanto importe, por moneda. */
    public record Serie(int anticipos, Map<String, BigDecimal> montos) {

        static Serie vacia() {
            return new Serie(0, new LinkedHashMap<>());
        }

        Serie sumar(int cuantos, String moneda, BigDecimal monto) {
            Map<String, BigDecimal> m = new LinkedHashMap<>(montos);
            m.merge(moneda, monto, BigDecimal::add);
            return new Serie(anticipos + cuantos, m);
        }
    }

    /**
     * @param vencidos       pendientes de factura pasados los dias de gracia
     * @param diasMasAntiguo antiguedad del pendiente de factura mas viejo; 0 si no tiene
     */
    public record Fila(String persona, Serie pendienteFactura, Serie enviadoCostos, Serie pagoPorConfirmar,
                       int vencidos, int diasMasAntiguo) {
    }

    public record Tablero(Agrupacion agrupacion, List<Fila> filas, int personas,
                          Serie pendienteFactura, Serie enviadoCostos, Serie pagoPorConfirmar,
                          List<String> areas, Instant calculadoEn, int diasGracia) {
    }

    public Tablero pendientes(Agrupacion agrupacion, AuthenticatedUser usuario) {
        List<String> areas = areasVisibles(usuario);
        String columna = agrupacion == Agrupacion.REGISTRADOR ? "a.email_usuario" : "a.solicitante";

        StringBuilder sql = new StringBuilder("""
                SELECT COALESCE(NULLIF(TRIM(%s), ''), '(sin dato)') AS persona,
                       s.situacion,
                       COALESCE(a.moneda, '—') AS moneda,
                       COUNT(*) AS anticipos,
                       COALESCE(SUM(a.importe), 0) AS monto,
                       COUNT(*) FILTER (WHERE s.inicio_plazo < :limite) AS vencidos,
                       MIN(s.inicio_plazo) AS mas_antiguo
                FROM anticipo a
                JOIN v_situacion_anticipo s ON s.sp_id = a.sp_id
                WHERE s.situacion IN ('PENDIENTE_FACTURA', 'EN_VALIDACION', 'PAGO_POR_CONFIRMAR')
                  -- Una justificacion aceptada exime de rendir: no es deuda, igual que en el bloqueo.
                  AND NOT (s.situacion = 'PENDIENTE_FACTURA' AND EXISTS (
                           SELECT 1 FROM justificacion j
                           WHERE j.anticipo_sp_id = a.sp_id AND j.estado = 'ACEPTADA'))
                """.formatted(columna));
        if (!areas.isEmpty()) {
            sql.append(" AND a.area_general IN (:areas)");
        }
        sql.append(" GROUP BY persona, s.situacion, moneda");

        var consulta = jdbc.sql(sql.toString())
                .param("limite", java.sql.Timestamp.from(
                        Instant.now().minus(props.rules().diasGraciaRendicion(), ChronoUnit.DAYS)));
        if (!areas.isEmpty()) {
            consulta = consulta.param("areas", areas);
        }

        record Bruto(String persona, String situacion, String moneda, int anticipos, BigDecimal monto,
                     int vencidos, Instant masAntiguo) {
        }
        List<Bruto> brutos = consulta.query((rs, n) -> new Bruto(
                rs.getString("persona"), rs.getString("situacion"), rs.getString("moneda"),
                rs.getInt("anticipos"), rs.getBigDecimal("monto"), rs.getInt("vencidos"),
                rs.getTimestamp("mas_antiguo").toInstant())).list();

        // Acumulacion por persona.
        record Acumulado(Serie[] series, int[] vencidos, Instant[] masAntiguo) {
        }
        Map<String, Acumulado> porPersona = new LinkedHashMap<>();
        Serie totalFactura = Serie.vacia();
        Serie totalCostos = Serie.vacia();
        Serie totalConfirmar = Serie.vacia();

        for (Bruto b : brutos) {
            Acumulado ac = porPersona.computeIfAbsent(b.persona(), k -> new Acumulado(
                    new Serie[] {Serie.vacia(), Serie.vacia(), Serie.vacia()}, new int[1], new Instant[1]));
            int indice = switch (b.situacion()) {
                case SituacionService.PENDIENTE_FACTURA -> 0;
                case SituacionService.EN_VALIDACION -> 1;
                default -> 2;
            };
            ac.series()[indice] = ac.series()[indice].sumar(b.anticipos(), b.moneda(), b.monto());
            if (indice == 0) {
                ac.vencidos()[0] += b.vencidos();
                if (ac.masAntiguo()[0] == null || b.masAntiguo().isBefore(ac.masAntiguo()[0])) {
                    ac.masAntiguo()[0] = b.masAntiguo();
                }
                totalFactura = totalFactura.sumar(b.anticipos(), b.moneda(), b.monto());
            } else if (indice == 1) {
                totalCostos = totalCostos.sumar(b.anticipos(), b.moneda(), b.monto());
            } else {
                totalConfirmar = totalConfirmar.sumar(b.anticipos(), b.moneda(), b.monto());
            }
        }

        Instant ahora = Instant.now();
        List<Fila> filas = new ArrayList<>();
        porPersona.forEach((persona, ac) -> filas.add(new Fila(persona, ac.series()[0], ac.series()[1],
                ac.series()[2], ac.vencidos()[0],
                ac.masAntiguo()[0] == null ? 0 : (int) ChronoUnit.DAYS.between(ac.masAntiguo()[0], ahora))));

        // De mayor a menor por lo pendiente por cerrar (factura + enviado a costos) en la moneda
        // dominante; a igualdad, por lo que depende de la persona: la factura.
        String dominante = dominante(totalFactura, totalCostos);
        filas.sort((x, y) -> {
            int porTotal = porCerrar(y, dominante).compareTo(porCerrar(x, dominante));
            if (porTotal != 0) {
                return porTotal;
            }
            return monto(y.pendienteFactura(), dominante).compareTo(monto(x.pendienteFactura(), dominante));
        });
        // Quien solo tiene pagos por confirmar no tiene nada exigible todavia: va al final.
        filas.sort((x, y) -> Boolean.compare(soloPorConfirmar(x), soloPorConfirmar(y)));

        return new Tablero(agrupacion, filas, filas.size(), totalFactura, totalCostos, totalConfirmar,
                areas, ahora, props.rules().diasGraciaRendicion());
    }

    private static boolean soloPorConfirmar(Fila f) {
        return f.pendienteFactura().anticipos() == 0 && f.enviadoCostos().anticipos() == 0;
    }

    private static BigDecimal porCerrar(Fila f, String moneda) {
        return monto(f.pendienteFactura(), moneda).add(monto(f.enviadoCostos(), moneda));
    }

    private static BigDecimal monto(Serie s, String moneda) {
        return s.montos().getOrDefault(moneda, BigDecimal.ZERO);
    }

    private static String dominante(Serie a, Serie b) {
        Map<String, BigDecimal> total = new LinkedHashMap<>(a.montos());
        b.montos().forEach((m, v) -> total.merge(m, v, BigDecimal::add));
        return total.entrySet().stream().max(Map.Entry.comparingByValue()).map(Map.Entry::getKey).orElse("US$");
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
}
