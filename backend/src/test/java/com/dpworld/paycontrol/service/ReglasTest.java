package com.dpworld.paycontrol.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.dpworld.paycontrol.config.PaycontrolProperties;
import com.dpworld.paycontrol.domain.Anticipo;
import com.dpworld.paycontrol.web.dto.SolicitudAnticipoRequest;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/** Reglas de negocio sin base de datos ni SharePoint: cada una fija una decision tomada con la usuaria. */
class ReglasTest {

    @Nested
    @DisplayName("Quien tiene el expediente en sus manos")
    class Responsable {

        @Test
        void cadaEstadoTieneUnSoloResponsable() {
            assertThat(ExpedienteService.responsableDe(null)).isEqualTo(ExpedienteService.Responsable.RENDIDOR);
            assertThat(ExpedienteService.responsableDe("OBSERVADO_POR_COSTOS"))
                    .as("devuelto: le toca a quien rinde, no a quien observo")
                    .isEqualTo(ExpedienteService.Responsable.RENDIDOR);
            assertThat(ExpedienteService.responsableDe("EN_COSTOS")).isEqualTo(ExpedienteService.Responsable.COSTOS);
            assertThat(ExpedienteService.responsableDe("OBSERVADO_POR_MESA")).isEqualTo(ExpedienteService.Responsable.COSTOS);
            assertThat(ExpedienteService.responsableDe("EN_MESA_PARTES")).isEqualTo(ExpedienteService.Responsable.MESA_PARTES);
            assertThat(ExpedienteService.responsableDe("EN_CONTABILIDAD")).isEqualTo(ExpedienteService.Responsable.CONTABILIDAD);
            assertThat(ExpedienteService.responsableDe("CERRADO")).isEqualTo(ExpedienteService.Responsable.CERRADO);
        }
    }

    @Nested
    @DisplayName("Anticipo directo")
    class Directo {

        @Test
        @DisplayName("Va a Costos solo si es directo, sigue Pendiente y ya tiene el PDF")
        void listoParaCostos() {
            assertThat(EnvioDirectoService.listoParaCostos(anticipo("Anticipo directo", "Pendiente", true))).isTrue();
            assertThat(EnvioDirectoService.listoParaCostos(anticipo("Anticipo directo", "Pendiente", false))).isFalse();
            assertThat(EnvioDirectoService.listoParaCostos(anticipo("Anticipo directo", "Enviado a costos", true))).isFalse();
            assertThat(EnvioDirectoService.listoParaCostos(anticipo("Pago por anticipo", "Pendiente", true))).isFalse();
            assertThat(EnvioDirectoService.listoParaCostos(anticipo(null, "Pendiente", true)))
                    .as("vacio cuenta como pago por anticipo").isFalse();
        }

        @Test
        @DisplayName("Solo el valor exacto marca un directo")
        void esDirecto() {
            assertThat(solicitud("Anticipo directo").esDirecto()).isTrue();
            assertThat(solicitud("Pago por anticipo").esDirecto()).isFalse();
            assertThat(solicitud(null).esDirecto()).isFalse();
        }

        private static Anticipo anticipo(String tipo, String estado, boolean pdf) {
            Anticipo a = new Anticipo();
            a.setTipoAnticipo(tipo);
            a.setEstado(estado);
            a.setPdfGenerado(pdf);
            return a;
        }

        private static SolicitudAnticipoRequest solicitud(String tipo) {
            return new SolicitudAnticipoRequest("SERVICIOS_LOGISTICOS_INTEGRALES", "Dry", "Mary Loza", "Concepto", null,
                    "BENEFICIARIO", "US$", BigDecimal.TEN, null, null, "No", "MEDU1234567", null, null, "CLL", tipo);
        }
    }

    @Nested
    @DisplayName("Rendido parcial")
    class Parcial {

        @Test
        @DisplayName("Solo se parte lo aprobado y enviado a contabilidad")
        void partible() {
            assertThat(ParticionService.motivoNoPartible(anticipo("Approved", true, "100"))).isNull();
            assertThat(ParticionService.motivoNoPartible(anticipo("Approved", false, "100"))).isNotNull();
            assertThat(ParticionService.motivoNoPartible(anticipo("Pending Approval", true, "100"))).isNotNull();
            assertThat(ParticionService.motivoNoPartible(anticipo("Approved", true, "0"))).isNotNull();
        }

        private static Anticipo anticipo(String status, boolean pdf, String importe) {
            Anticipo a = new Anticipo();
            a.setStatusAprob(status);
            a.setPdfGenerado(pdf);
            a.setImporte(new BigDecimal(importe));
            return a;
        }
    }

    @Nested
    @DisplayName("Integral")
    class Integral {

        @Test
        @DisplayName("Se unen con « - » sin pasar de los 255 caracteres de la columna")
        void unirRespetaLaColumna() {
            assertThat(BuscadorIntegral.unir(List.of("I26-1", "E26-2"))).isEqualTo("I26-1 - E26-2");
            List<String> muchos = new ArrayList<>(Collections.nCopies(40, "I26-123456"));
            String unido = BuscadorIntegral.unir(muchos);
            assertThat(unido.length()).isLessThanOrEqualTo(BuscadorIntegral.LARGO_MAXIMO);
            assertThat(unido).endsWith("I26-123456");
        }

        @Test
        @DisplayName("Se busca mientras haya menos Integrales que documentos")
        void necesitaBusqueda() {
            assertThat(RebusquedaIntegralService.necesitaBusqueda("MEDU1234567", null, false, "")).isTrue();
            assertThat(RebusquedaIntegralService.necesitaBusqueda("MEDU1234567", null, false, "I26-488647")).isFalse();
            assertThat(RebusquedaIntegralService.necesitaBusqueda("MEDU1234567 - HLCU7654321", null, false, "I26-488647"))
                    .isTrue();
            assertThat(RebusquedaIntegralService.necesitaBusqueda("No aplica", null, false, "")).isFalse();
        }
    }

    @Nested
    @DisplayName("Correo de registro")
    class CorreoDeRegistro {

        @Test
        @DisplayName("El buzon de prueba sale del propio token de correo, sin pedir el perfil")
        void buzonDelToken() {
            String claims = java.util.Base64.getUrlEncoder().withoutPadding()
                    .encodeToString("{\"upn\":\"Fray.Poma@pe.dpworld.com\",\"scp\":\"Mail.Send\"}".getBytes());
            assertThat(com.dpworld.paycontrol.graph.GraphMailClient.correoDelToken("cabecera." + claims + ".firma"))
                    .isEqualTo("fray.poma@pe.dpworld.com");
        }

        @Test
        @DisplayName("Las areas se reconocen con o sin tildes y en cualquier caja")
        void normaliza() {
            assertThat(DestinatariosService.normalizar(" Servicios  Logísticos Integrales"))
                    .isEqualTo("SERVICIOS LOGISTICOS INTEGRALES");
        }
    }

    @Nested
    @DisplayName("Acceso (F6)")
    class Acceso {

        @Test
        @DisplayName("Se acepta cualquier proveedor; no listas ni textos que no son un correo")
        void formato() {
            assertThat(AccesoService.formatoValido("tramites@gmail.com")).isTrue();
            assertThat(AccesoService.formatoValido(" Agencia@Aduanas-Sur.com.pe ")).isTrue();
            assertThat(AccesoService.formatoValido("a@x.com;b@y.com")).isFalse();
            assertThat(AccesoService.formatoValido("sin arroba")).isFalse();
            assertThat(AccesoService.formatoValido("a@b")).isFalse();
        }

        @Test
        @DisplayName("El estado de la cuenta sigue el orden del alta: cuenta, contraseña, segundo factor")
        void estadoCuenta() {
            java.time.Instant t = java.time.Instant.parse("2026-09-28T10:00:00Z");
            assertThat(AccesoService.estadoCuenta(null)).isEqualTo("SIN_CUENTA");
            assertThat(AccesoService.estadoCuenta(cuenta(false, false, null, t))).isEqualTo("SIN_CONTRASENA");
            assertThat(AccesoService.estadoCuenta(cuenta(true, false, t, t))).isEqualTo("SIN_SEGUNDO_FACTOR");
            assertThat(AccesoService.estadoCuenta(cuenta(true, true, t, t))).isEqualTo("ACTIVA");
        }

        private static com.dpworld.paycontrol.security.CuentasFirebase.Cuenta cuenta(boolean contrasena, boolean mfa,
                                                                                    java.time.Instant acceso,
                                                                                    java.time.Instant creada) {
            return new com.dpworld.paycontrol.security.CuentasFirebase.Cuenta("uid", "a@b.com", true, false, mfa,
                    contrasena, creada, acceso);
        }
    }

    @Nested
    @DisplayName("Migracion al historico")
    class Migracion {

        @Test
        @DisplayName("Se migran rendidos, anulados y aplicados; nada mas")
        void estadosMigrables() {
            assertThat(MigracionHistoricoService.ESTADOS_MIGRABLES)
                    .containsExactlyInAnyOrder("Rendido a contabilidad", "Anulado", "Aplicado");
        }

        @Test
        @DisplayName("Los nombres internos de las versiones llegan escapados")
        void nombreInterno() {
            assertThat(MigracionHistoricoService.nombreInterno("Email_x005f_agencia")).isEqualTo("Email_agencia");
            assertThat(MigracionHistoricoService.nombreInterno("OData__UIVersionString")).isEqualTo("_UIVersionString");
            assertThat(MigracionHistoricoService.nombreInterno("Estado")).isEqualTo("Estado");
        }
    }
}
