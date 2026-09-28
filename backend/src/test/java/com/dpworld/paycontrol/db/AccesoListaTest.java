package com.dpworld.paycontrol.db;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.dpworld.paycontrol.config.PaycontrolProperties;
import com.dpworld.paycontrol.security.AuditService;
import com.dpworld.paycontrol.security.CuentasFirebase;
import com.dpworld.paycontrol.service.AccesoService;
import com.dpworld.paycontrol.service.ReglaNegocioException;
import java.util.List;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Lista blanca de acceso (F6) contra un Postgres de verdad: que entra quien debe por la fuente
 * automatica, que un desactivado no vuelve y que una agencia no puede tener roles.
 */
@Testcontainers
class AccesoListaTest {

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine");

    static JdbcClient jdbc;
    AccesoService acceso;

    @BeforeAll
    static void migrar() {
        Flyway.configure()
                .dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
                .locations("classpath:db/migration")
                .load()
                .migrate();
        jdbc = JdbcClient.create(new DriverManagerDataSource(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword()));
    }

    @BeforeEach
    @SuppressWarnings("unchecked")
    void preparar() {
        jdbc.sql("""
                DELETE FROM acceso_solicitud; DELETE FROM acceso_autorizado; DELETE FROM usuario_rol;
                DELETE FROM anticipo; DELETE FROM persona_alias; DELETE FROM ejecutivo;
                """).update();
        PaycontrolProperties props = mock(PaycontrolProperties.class);
        PaycontrolProperties.Rules rules = mock(PaycontrolProperties.Rules.class);
        when(props.rules()).thenReturn(rules);
        when(rules.adminEmails()).thenReturn(List.of("arranque@pe.dpworld.com"));
        ObjectProvider<CuentasFirebase> sinFirebase = mock(ObjectProvider.class);
        acceso = new AccesoService(jdbc, props, sinFirebase, null, mock(AuditService.class));
    }

    @Test
    @DisplayName("Entran quien registro anticipos y los ejecutivos activos por su correo de acceso")
    void fuenteAutomatica() {
        jdbc.sql("INSERT INTO anticipo (sp_id, email_usuario) VALUES (1, ' Ana.Perez@pe.dpworld.com'), (2, 'a@x.com;b@y.com')")
                .update();
        jdbc.sql("INSERT INTO ejecutivo (nombre, email, area_clave, activo) VALUES"
                 + " ('Luis', 'i:0#.f|membership|luis@dpworld.com', 'DRY', TRUE),"
                 + " ('Retirado', 'viejo@dpworld.com', 'DRY', FALSE)").update();
        jdbc.sql("INSERT INTO persona_alias (email_login, email_claims, origen, verificado) VALUES"
                 + " ('luis@pe.dpworld.com', 'i:0#.f|membership|luis@dpworld.com', 'GRAPH', TRUE),"
                 + " ('viejo@pe.dpworld.com', 'viejo@dpworld.com', 'GRAPH', TRUE)").update();

        assertThat(acceso.actualizarAutomaticos()).isEqualTo(2);
        assertThat(acceso.autorizacion("ana.perez@pe.dpworld.com")).isPresent();
        assertThat(acceso.autorizacion("LUIS@pe.dpworld.com")).isPresent();
        assertThat(acceso.autorizacion("viejo@pe.dpworld.com")).as("ejecutivo inactivo").isEmpty();
        assertThat(acceso.autorizacion("a@x.com")).as("una lista con ; no es un correo").isEmpty();
        assertThat(acceso.autorizacion("cualquiera@dpworld.com")).as("el dominio ya no basta").isEmpty();
        assertThat(acceso.autorizacion("arranque@pe.dpworld.com")).as("administrador de arranque").isPresent();
    }

    @Test
    @DisplayName("Un correo automatico desactivado no vuelve con la sincronizacion")
    void desactivadoNoVuelve() {
        jdbc.sql("INSERT INTO anticipo (sp_id, email_usuario) VALUES (1, 'ana@pe.dpworld.com')").update();
        acceso.actualizarAutomaticos();
        acceso.desactivar("ana@pe.dpworld.com", "Dejó la empresa", "admin@pe.dpworld.com");
        assertThat(acceso.actualizarAutomaticos()).isZero();
        assertThat(acceso.autorizacion("ana@pe.dpworld.com")).isEmpty();
        acceso.reactivar("ana@pe.dpworld.com", "admin@pe.dpworld.com");
        assertThat(acceso.autorizacion("ana@pe.dpworld.com")).isPresent();
    }

    @Test
    @DisplayName("Una agencia entra con cualquier proveedor de correo y es agencia")
    void agencia() {
        acceso.autorizar("Tramites.Aduana@gmail.com", "AGENCIA", "Aduanas del Sur", null, "admin@pe.dpworld.com");
        assertThat(acceso.autorizacion("tramites.aduana@gmail.com")).hasValueSatisfying(a ->
                assertThat(a.esAgencia()).isTrue());
        assertThatThrownBy(() -> acceso.autorizar("otra@hotmail.com", "AGENCIA", " ", null, "admin@pe.dpworld.com"))
                .isInstanceOf(ReglaNegocioException.class).hasMessageContaining("agencia");
    }

    @Test
    @DisplayName("No se hace agencia a quien tiene un rol")
    void agenciaSinRoles() {
        jdbc.sql("INSERT INTO usuario_rol (email, rol, creado_por) VALUES ('costos@gmail.com', 'COSTOS', 'x')").update();
        assertThatThrownBy(() -> acceso.autorizar("costos@gmail.com", "AGENCIA", "Agencia", null, "admin@pe.dpworld.com"))
                .isInstanceOf(ReglaNegocioException.class).hasMessageContaining("roles");
    }

    @Test
    @DisplayName("Nadie se quita el acceso a si mismo ni al administrador de arranque")
    void salvaguardas() {
        acceso.autorizar("admin@pe.dpworld.com", "INTERNO", null, null, "arranque@pe.dpworld.com");
        assertThatThrownBy(() -> acceso.desactivar("admin@pe.dpworld.com", "Prueba de motivo", "admin@pe.dpworld.com"))
                .isInstanceOf(ReglaNegocioException.class);
        assertThatThrownBy(() -> acceso.desactivar("arranque@pe.dpworld.com", "Prueba de motivo", "admin@pe.dpworld.com"))
                .isInstanceOf(ReglaNegocioException.class);
    }

    @Test
    @DisplayName("Pedir un enlace sin estar en la lista queda como intento no autorizado")
    void intentoNoAutorizado() throws Exception {
        acceso.solicitarEnlace("Intruso@Gmail.com", "10.0.0.1");
        // Se procesa en segundo plano, a proposito: el tiempo de respuesta no debe delatar nada.
        String resultado = null;
        for (int i = 0; i < 50 && !"NO_AUTORIZADO".equals(resultado); i++) {
            Thread.sleep(100);
            resultado = jdbc.sql("SELECT resultado FROM acceso_solicitud WHERE email = 'intruso@gmail.com'")
                    .query(String.class).optional().orElse(null);
        }
        assertThat(resultado).isEqualTo("NO_AUTORIZADO");
        assertThat(acceso.panel().intentos()).extracting(AccesoService.Intento::email).containsExactly("intruso@gmail.com");
    }
}
