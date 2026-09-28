package com.dpworld.paycontrol.db;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.dpworld.paycontrol.service.IdempotenciaService;
import com.dpworld.paycontrol.service.ReglaNegocioException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Map;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Un reintento del mismo formulario no crea un segundo anticipo (despliegue detras de Cloudflare,
 * que corta a los 100 s aunque el servidor termine el registro).
 */
@Testcontainers
class IdempotenciaTest {

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine");

    static IdempotenciaService idem;

    @BeforeAll
    static void migrar() {
        Flyway.configure().dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
                .locations("classpath:db/migration").load().migrate();
        idem = new IdempotenciaService(JdbcClient.create(new DriverManagerDataSource(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())), new ObjectMapper());
    }

    @Test
    @DisplayName("Completado: el reintento recibe el mismo registro y no sigue")
    void reintentoDevuelveElRegistro() {
        String clave = "3f1c7a52-8d4e-4b6a-9c1e-000000000001";
        assertThat(idem.reservar(clave, "ana@pe.dpworld.com", "/solicitudes").seguir()).isTrue();
        idem.completar(clave, Map.of("id", 4701, "codigoAnticipo", "VB4701-09-26"));
        IdempotenciaService.Reserva otra = idem.reservar(clave, "ana@pe.dpworld.com", "/solicitudes");
        assertThat(otra.seguir()).isFalse();
        assertThat(otra.respuestaPrevia()).contains("VB4701-09-26");
    }

    @Test
    @DisplayName("En proceso: el reintento se rechaza hasta que termine")
    void enProceso() {
        String clave = "3f1c7a52-8d4e-4b6a-9c1e-000000000002";
        idem.reservar(clave, "ana@pe.dpworld.com", "/solicitudes");
        assertThatThrownBy(() -> idem.reservar(clave, "ana@pe.dpworld.com", "/solicitudes"))
                .isInstanceOf(ReglaNegocioException.class).hasMessageContaining("ya se está registrando");
    }

    @Test
    @DisplayName("Fallido o sin crear nada: se puede volver a intentar con la misma clave")
    void liberada() {
        String clave = "3f1c7a52-8d4e-4b6a-9c1e-000000000003";
        idem.reservar(clave, "ana@pe.dpworld.com", "/solicitudes/directo");
        idem.liberar(clave);
        assertThat(idem.reservar(clave, "ana@pe.dpworld.com", "/solicitudes/directo").seguir()).isTrue();
    }

    @Test
    @DisplayName("La clave de otra persona no sirve para leer su respuesta")
    void claveAjena() {
        String clave = "3f1c7a52-8d4e-4b6a-9c1e-000000000004";
        idem.reservar(clave, "ana@pe.dpworld.com", "/solicitudes");
        idem.completar(clave, Map.of("id", 1));
        assertThatThrownBy(() -> idem.reservar(clave, "otra@gmail.com", "/solicitudes"))
                .isInstanceOf(ReglaNegocioException.class);
    }

    @Test
    @DisplayName("Sin clave, se sigue como antes")
    void sinClave() {
        assertThat(idem.reservar(null, "ana@pe.dpworld.com", "/solicitudes").seguir()).isTrue();
        assertThat(idem.reservar("corta", "ana@pe.dpworld.com", "/solicitudes").seguir()).isTrue();
    }
}
