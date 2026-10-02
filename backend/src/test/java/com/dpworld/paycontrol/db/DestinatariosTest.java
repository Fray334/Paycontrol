package com.dpworld.paycontrol.db;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.dpworld.paycontrol.graph.DirectorioCorreoClient;
import com.dpworld.paycontrol.security.AuditService;
import com.dpworld.paycontrol.security.AuthenticatedUser;
import com.dpworld.paycontrol.service.DestinatariosService;
import com.dpworld.paycontrol.service.IdentidadService;
import com.dpworld.paycontrol.service.ReglaNegocioException;
import java.util.Optional;
import java.util.Set;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Destinatarios del correo de registro (docs/specs/destinatarios-registro.md) contra un Postgres
 * real, con la migracion V30 que copia lo que habia en application.yml.
 */
@Testcontainers
class DestinatariosTest {

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine");

    static JdbcClient jdbc;
    DestinatariosService servicio;
    IdentidadService identidad;
    DirectorioCorreoClient directorio;

    static final AuthenticatedUser GENERAL = new AuthenticatedUser("u1", "admin@pe.dpworld.com", "Admin", true, true,
            Set.of(AuthenticatedUser.Role.SOLICITANTE, AuthenticatedUser.Role.ADMIN));
    static final AuthenticatedUser DE_DRY = new AuthenticatedUser("u2", "dry@pe.dpworld.com", "Dry", true, true,
            Set.of(AuthenticatedUser.Role.SOLICITANTE));

    @BeforeAll
    static void migrar() {
        Flyway.configure().dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
                .locations("classpath:db/migration").load().migrate();
        jdbc = JdbcClient.create(new DriverManagerDataSource(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword()));
    }

    @BeforeEach
    void preparar() {
        jdbc.sql("DELETE FROM correo_destinatario WHERE creado_por <> 'migracion'").update();
        jdbc.sql("UPDATE correo_destinatario SET activo = TRUE, quitado_por = NULL, quitado_en = NULL").update();
        identidad = mock(IdentidadService.class);
        when(identidad.areasAdministradas("dry@pe.dpworld.com")).thenReturn(Set.of("DRY"));
        when(identidad.areasAdministradas("admin@pe.dpworld.com")).thenReturn(Set.of());
        directorio = mock(DirectorioCorreoClient.class);
        when(directorio.porCorreo(anyString())).thenAnswer(i -> Optional.of(new DirectorioCorreoClient.Entrada(
                "USUARIO", "Persona", ((String) i.getArgument(0)).toLowerCase(), "DP World Logistics", null, null)));
        servicio = new DestinatariosService(jdbc, identidad, directorio, mock(AuditService.class));
    }

    @Test
    @DisplayName("La migracion conserva lo que habia: Costos en Callao, y Paita solo en sede PAI")
    void migracion() {
        assertThat(servicio.resolver("Costos", "Costos", "CLL").cc()).containsExactlyInAnyOrder(
                "dpwl.gestiondevb@dpworld.com", "dpwl.slianalisis@dpworld.com", "mvilca@pe.dpworld.com",
                "dpwl.controlcostos@dpworld.com");
        assertThat(servicio.resolver("Costos", "Costos", "PAI").cc()).contains("dpwl.costospaita@dpworld.com");
        assertThat(servicio.resolver("Servicios Logísticos Integrales", "Dry", "PAI").cc())
                .as("Paita solo cambia Costos").doesNotContain("dpwl.costospaita@dpworld.com");
        assertThat(servicio.resolver("FFWW", "FFWW Pricing", "CLL").cc())
                .containsExactlyInAnyOrder("dpwl.opsairff@dpworld.com", "dpwl.opsoceanff@dpworld.com");
        assertThat(servicio.resolver("Transporte", null, "CLL").cc()).hasSize(3);
        assertThat(servicio.resolver("Servicios Logísticos Integrales", "Dry", "CLL").para()).isEmpty();
    }

    @Test
    @DisplayName("Un area especifica anade lo suyo, en Para o en CC, y solo a esa area")
    void areaEspecifica() {
        long dry = idArea("Dry");
        servicio.agregar(new DestinatariosService.Nuevo("SERVICIOS_LOGISTICOS_INTEGRALES", dry, null, "PARA",
                "Jefe.Dry@dpworld.com"), DE_DRY);
        assertThat(servicio.resolver("Servicios Logísticos Integrales", "Dry", "CLL").para())
                .containsExactly("jefe.dry@dpworld.com");
        assertThat(servicio.resolver("Servicios Logísticos Integrales", "Reefer", "CLL").para()).isEmpty();
    }

    @Test
    @DisplayName("El administrador de area no toca la lista general ni otra area")
    void permisos() {
        assertThatThrownBy(() -> servicio.agregar(new DestinatariosService.Nuevo("SERVICIOS_LOGISTICOS_INTEGRALES",
                null, null, "CC", "x@dpworld.com"), DE_DRY))
                .isInstanceOf(ReglaNegocioException.class).hasMessageContaining("administrador general");
        long reefer = idArea("Reefer");
        assertThatThrownBy(() -> servicio.agregar(new DestinatariosService.Nuevo("SERVICIOS_LOGISTICOS_INTEGRALES",
                reefer, null, "CC", "x@dpworld.com"), DE_DRY))
                .isInstanceOf(ReglaNegocioException.class).hasMessageContaining("áreas que administra");
        long general = jdbc.sql("SELECT id FROM correo_destinatario WHERE area_general_clave = 'COSTOS' LIMIT 1")
                .query(Long.class).single();
        assertThatThrownBy(() -> servicio.quitar(general, DE_DRY)).isInstanceOf(ReglaNegocioException.class);
        assertThat(servicio.listar(DE_DRY)).singleElement().satisfies(g -> {
            assertThat(g.clave()).isEqualTo("SERVICIOS_LOGISTICOS_INTEGRALES");
            assertThat(g.editable()).isFalse();
            assertThat(g.areas()).extracting(DestinatariosService.AreaEspecifica::etiqueta).containsExactly("Dry");
        });
    }

    @Test
    @DisplayName("Solo se anade lo que esta en el directorio, y no dos veces en el mismo sitio")
    void directorio() {
        when(directorio.porCorreo("inventado@gmail.com")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> servicio.agregar(new DestinatariosService.Nuevo("COSTOS", null, null, "CC",
                "inventado@gmail.com"), GENERAL)).isInstanceOf(ReglaNegocioException.class);
        assertThatThrownBy(() -> servicio.agregar(new DestinatariosService.Nuevo("COSTOS", null, null, "CC",
                "dpwl.controlcostos@dpworld.com"), GENERAL)).hasMessageContaining("ya está");
    }

    @Test
    @DisplayName("Quitar no borra: queda quien lo quito, y deja de recibir")
    void quitar() {
        long id = jdbc.sql("SELECT id FROM correo_destinatario WHERE email = 'dpwl.controlcostos@dpworld.com'")
                .query(Long.class).single();
        servicio.quitar(id, GENERAL);
        assertThat(servicio.resolver("Costos", "Costos", "CLL").cc()).doesNotContain("dpwl.controlcostos@dpworld.com");
        assertThat(jdbc.sql("SELECT quitado_por FROM correo_destinatario WHERE id = :id").param("id", id)
                .query(String.class).single()).isEqualTo("admin@pe.dpworld.com");
    }

    @Test
    @DisplayName("Arranca en ACTIVO y solo el administrador general cambia el modo")
    void modo() {
        assertThat(servicio.modo()).isEqualTo(DestinatariosService.Modo.ACTIVO);
        assertThatThrownBy(() -> servicio.cambiarModo(DestinatariosService.Modo.PRUEBA, DE_DRY))
                .isInstanceOf(ReglaNegocioException.class);
        servicio.cambiarModo(DestinatariosService.Modo.PRUEBA, GENERAL);
        assertThat(servicio.modo()).isEqualTo(DestinatariosService.Modo.PRUEBA);
        servicio.cambiarModo(DestinatariosService.Modo.ACTIVO, GENERAL);
    }

    private static long idArea(String etiqueta) {
        return jdbc.sql("SELECT id FROM area WHERE etiqueta = :e").param("e", etiqueta).query(Long.class).single();
    }
}
