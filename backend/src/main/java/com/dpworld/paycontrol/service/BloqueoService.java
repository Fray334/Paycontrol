package com.dpworld.paycontrol.service;

import com.dpworld.paycontrol.config.PaycontrolProperties;
import com.dpworld.paycontrol.domain.Anticipo;
import com.dpworld.paycontrol.domain.Apelacion;
import com.dpworld.paycontrol.domain.Bloqueo;
import com.dpworld.paycontrol.repo.AnticipoRepository;
import com.dpworld.paycontrol.repo.ApelacionRepository;
import com.dpworld.paycontrol.repo.BloqueoRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Regla de rendicion: quien deja anticipos sin factura deja de poder pedir mas.
 *
 * <p>Es la pieza que no existia en la Power App y que explica los 1 159 registros historicos
 * sin factura. El bloqueo se calcula, no se declara: basta con subir la factura o con que un
 * administrador acepte la justificacion para que el usuario recupere el acceso.
 *
 * <p>Un anticipo cuenta como pendiente cuando cumple todo esto:
 * <ul>
 *   <li>no tiene factura adjunta;</li>
 *   <li>supera el periodo de gracia configurado;</li>
 *   <li>no esta anulado ni aplicado;</li>
 *   <li>no tiene una justificacion aceptada.</li>
 * </ul>
 */
@Service
public class BloqueoService {

    private static final Logger log = LoggerFactory.getLogger(BloqueoService.class);

    private final AnticipoRepository anticipos;
    private final BloqueoRepository bloqueos;
    private final ApelacionRepository apelaciones;
    private final PaycontrolProperties props;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate transacciones;
    private final IdentidadService identidad;

    public BloqueoService(AnticipoRepository anticipos,
                          BloqueoRepository bloqueos,
                          ApelacionRepository apelaciones,
                          PaycontrolProperties props,
                          ObjectMapper objectMapper,
                          PlatformTransactionManager gestorTransacciones,
                          IdentidadService identidad) {
        this.anticipos = anticipos;
        this.bloqueos = bloqueos;
        this.apelaciones = apelaciones;
        this.props = props;
        this.identidad = identidad;
        this.objectMapper = objectMapper;
        this.transacciones = new TransactionTemplate(gestorTransacciones);
        this.transacciones.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /** Excepcion de negocio: el controlador la traduce a 409 con el detalle de pendientes. */
    public static class UsuarioBloqueadoException extends RuntimeException {
        private final transient Estado estado;

        public UsuarioBloqueadoException(Estado estado) {
            super("El usuario tiene pendientes de rendicion");
            this.estado = estado;
        }

        public Estado estado() {
            return estado;
        }
    }

    /**
     * @param propio        cierto si lo registro el propio usuario que consulta. Cuando es falso
     *                      el bloqueo viene del ejecutivo elegido, y el usuario NO puede rendirlo
     *                      ni justificarlo: ambas operaciones exigen ser el titular.
     * @param registradoPor correo de quien lo registro, para saber a quien reclamar.
     */
    public record Pendiente(Long spId, String codigoAnticipo, String razonSocial, String moneda,
                            BigDecimal importe, Instant fecha, long diasTranscurridos,
                            boolean tieneJustificacionPendiente, boolean propio,
                            String registradoPor, String solicitante) {
    }

    public record Estado(boolean bloqueado, int pendientes, int maximoPermitido,
                         List<Pendiente> detalle, boolean apelacionEnCurso, String mensaje) {
    }

    /**
     * Situacion de rendicion de UNA persona: la que inicia sesion con este correo.
     *
     * <p>Cuentan sus anticipos por dos vias: los que registro ella y los que se pidieron a su
     * nombre como ejecutivo. Nada mas. Que el ejecutivo elegido en el formulario tenga deudas es
     * asunto suyo y de quien se las registro, no de quien va a pedir ahora.
     */
    @Transactional(readOnly = true)
    public Estado evaluar(String email) {
        if (!props.rules().bloqueoActivo()) {
            return new Estado(false, 0, props.rules().maxPendientesSinRendir(), List.of(), false, null);
        }

        Instant limite = Instant.now().minus(props.rules().diasGraciaRendicion(), ChronoUnit.DAYS);
        Instant corte = fechaCorte();

        List<String> nombres = identidad.nombresParaConsulta(email);

        List<Anticipo> pendientes = anticipos.pendientesDeRendicion(email, nombres, limite, corte);

        List<Pendiente> detalle = pendientes.stream()
                .map(a -> new Pendiente(
                        a.getSpId(),
                        a.getCodigoAnticipo(),
                        a.getRazonSocial(),
                        a.getMoneda(),
                        a.getImporte(),
                        a.getFecha(),
                        a.getFecha() == null ? 0 : ChronoUnit.DAYS.between(a.getFecha(), Instant.now()),
                        false,
                        a.getEmailUsuario() != null && a.getEmailUsuario().equalsIgnoreCase(email),
                        a.getEmailUsuario(),
                        a.getSolicitante()))
                .toList();

        // Un bloqueo manual pesa por encima del calculo automatico.
        boolean bloqueoManual = bloqueos.findByEmailUsuarioIgnoreCaseAndActivoTrue(email).stream()
                .anyMatch(b -> Bloqueo.MOTIVO_MANUAL.equals(b.getMotivo()));

        int maximo = props.rules().maxPendientesSinRendir();
        boolean bloqueado = bloqueoManual || detalle.size() >= maximo;

        boolean apelacionEnCurso = apelaciones
                .existsByEmailUsuarioIgnoreCaseAndEstado(email, Apelacion.PENDIENTE);

        String mensaje = null;
        if (bloqueado) {
            mensaje = bloqueoManual
                    ? "Su acceso para registrar solicitudes fue suspendido por un administrador."
                    : redactarMensaje(detalle);
        }

        return new Estado(bloqueado, detalle.size(), maximo, detalle, apelacionEnCurso, mensaje);
    }

    /**
     * Redacta el motivo del bloqueo distinguiendo por que via llega cada pendiente.
     *
     * <p>Todos son suyos, pero por dos caminos distintos: unos los registro el usuario y otros se
     * pidieron a su nombre. Decirlo importa porque quien no reconoce un anticipo suele haberlo
     * recibido por la segunda via, y necesita saber quien lo tramito para pedirle la factura.
     */
    private String redactarMensaje(List<Pendiente> detalle) {
        long aNombreSuyo = detalle.stream().filter(p -> !p.propio()).count();
        String cierre = " Adjunte la(s) factura(s) o registre una justificacion para volver a "
                        + "solicitar pagos.";

        if (aNombreSuyo == 0) {
            return "Tiene " + detalle.size() + " anticipo(s) sin rendir." + cierre;
        }
        if (aNombreSuyo == detalle.size()) {
            return "Tiene " + detalle.size() + " anticipo(s) sin rendir pedidos a su nombre por "
                   + "otra persona. Puede rendirlos usted mismo." + cierre;
        }
        return "Tiene " + detalle.size() + " anticipo(s) sin rendir (" + aNombreSuyo
               + " pedidos a su nombre por otra persona)." + cierre;
    }

    /**
     * Comprueba y lanza si el usuario no puede registrar una nueva solicitud.
     *
     * <p>Solo se evalua a quien opera. El ejecutivo elegido en el formulario NO entra: sus
     * pendientes lo bloquean a el y a quien se los registro, que son los dos que pueden
     * rendirlos, pero no impiden que un tercero le tramite un anticipo nuevo.
     */
    @Transactional
    public void exigirPuedeSolicitar(String email) {
        Estado estado = evaluar(email);
        if (estado.bloqueado()) {
            registrarBloqueo(email, estado);
            throw new UsuarioBloqueadoException(estado);
        }
        // Situacion regularizada: se cierra cualquier bloqueo automatico que siguiese abierto.
        levantarBloqueosAutomaticos(email);
    }

    /**
     * Deja constancia del bloqueo.
     *
     * <p>Va en una transaccion propia a proposito. {@link #exigirPuedeSolicitar} lanza justo
     * despues de llamar aqui, y una excepcion no comprobada revierte la transaccion en curso: con
     * la propagacion por defecto este INSERT se descartaba siempre y la tabla {@code bloqueo}
     * quedaba vacia por muchos bloqueos que se produjeran. El sintoma era mudo — no fallaba
     * nada, simplemente no habia rastro que auditar.
     */
    private void registrarBloqueo(String email, Estado estado) {
        transacciones.executeWithoutResult(status -> {
            boolean yaRegistrado = bloqueos.findByEmailUsuarioIgnoreCaseAndActivoTrue(email).stream()
                    .anyMatch(b -> Bloqueo.MOTIVO_PENDIENTES.equals(b.getMotivo()));
            if (yaRegistrado) {
                return;
            }
            Bloqueo bloqueo = new Bloqueo();
            bloqueo.setEmailUsuario(email);
            bloqueo.setMotivo(Bloqueo.MOTIVO_PENDIENTES);
            bloqueo.setDetalle(serializar(Map.of(
                    "pendientes", estado.pendientes(),
                    "ids", estado.detalle().stream().map(Pendiente::spId).toList(),
                    "ajenos", estado.detalle().stream().filter(p -> !p.propio()).count())));
            bloqueos.save(bloqueo);
            log.info("Usuario {} bloqueado por {} pendiente(s) de rendicion", email, estado.pendientes());
        });
    }

    @Transactional
    public void levantarBloqueosAutomaticos(String email) {
        List<Bloqueo> activos = bloqueos.findByEmailUsuarioIgnoreCaseAndActivoTrue(email);
        for (Bloqueo b : activos) {
            if (Bloqueo.MOTIVO_PENDIENTES.equals(b.getMotivo())) {
                b.setActivo(false);
                b.setResueltoEn(Instant.now());
                b.setResueltoPor("sistema");
                b.setNotaResolucion("Pendientes regularizados");
                bloqueos.save(b);
                log.info("Bloqueo automatico levantado para {}", email);
            }
        }
    }

    /**
     * Instante desde el que se contabilizan pendientes. Sin fecha configurada se devuelve el
     * origen del tiempo, es decir, se cuenta todo el historico.
     */
    private Instant fechaCorte() {
        java.time.LocalDate corte = props.rules().fechaCorteRendicion();
        if (corte == null) {
            return Instant.EPOCH;
        }
        return corte.atStartOfDay(java.time.ZoneId.of(props.rules().zonaHoraria())).toInstant();
    }

    private String serializar(Map<String, ?> datos) {
        try {
            return objectMapper.writeValueAsString(datos);
        } catch (Exception e) {
            return null;
        }
    }
}
