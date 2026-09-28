package com.dpworld.paycontrol.db;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * La vista {@code v_situacion_anticipo} decide que es deuda, que bloquea y que cuenta en el tablero.
 * Se ha corregido varias veces (V19, V22, V23, V25, V26, V27) y cada correccion vino de un caso real
 * mal contado; estas pruebas fijan cada una de esas decisiones contra un Postgres de verdad, con todas
 * las migraciones aplicadas en orden como en produccion.
 */
@Testcontainers
class SituacionAnticipoVistaTest {

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine");

    static Connection db;

    @BeforeAll
    static void migrar() throws Exception {
        Flyway.configure()
                .dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
                .locations("classpath:db/migration")
                .load()
                .migrate();
        db = DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
    }

    @AfterAll
    static void cerrar() throws Exception {
        db.close();
    }

    @BeforeEach
    void limpiar() throws Exception {
        try (Statement s = db.createStatement()) {
            s.execute("DELETE FROM particion; DELETE FROM confirmacion_pago; DELETE FROM documento; DELETE FROM anticipo;");
        }
    }

    // --- Estados terminales y del recorrido ------------------------------------------------

    @Test
    @DisplayName("Anulado, Rendido a contabilidad y Aplicado")
    void terminales() throws Exception {
        anticipo(1).estado("Anulado").guardar();
        anticipo(2).estado("Rendido a contabilidad").guardar();
        anticipo(3).estado("Aplicado").guardar();
        assertThat(situacion(1)).isEqualTo("ANULADO");
        assertThat(situacion(2)).isEqualTo("CERRADO");
        assertThat(situacion(3)).isEqualTo("CERRADO");
    }

    @Test
    @DisplayName("Enviado a costos: ya rindio, falta que se cierre")
    void enCostos() throws Exception {
        anticipo(1).estado("Enviado a costos").guardar();
        assertThat(situacion(1)).isEqualTo("EN_VALIDACION");
    }

    @Test
    @DisplayName("En revision es deuda siempre, conste el pago o no (V23)")
    void devueltoSiempreEsDeuda() throws Exception {
        anticipo(1).estado("En revisión").aprobado().conPdf().guardar();
        anticipo(2).estado("En revisión").aprobado().conPdf().conConstancia().guardar();
        assertThat(situacion(1)).isEqualTo("PENDIENTE_FACTURA");
        assertThat(situacion(2)).isEqualTo("PENDIENTE_FACTURA");
        assertThat(pagoPorConfirmar(1)).as("sin prueba, el pago sigue por confirmar").isTrue();
    }

    // --- Aprobacion (V26) ------------------------------------------------------------------

    @Test
    @DisplayName("En aprobacion, listo para contabilidad y rechazado son tres cosas distintas (V26)")
    void aprobacion() throws Exception {
        anticipo(1).statusAprob("Pending Approval").guardar();
        anticipo(2).aprobado().guardar();
        anticipo(3).statusAprob("Rejected").conPdf().guardar();
        assertThat(situacion(1)).isEqualTo("EN_APROBACION");
        assertThat(situacion(2)).as("aprobado sin PDF").isEqualTo("APROBADO");
        assertThat(situacion(3)).as("un rechazado con PDF no es deuda").isEqualTo("RECHAZADO");
    }

    // --- El pago solo con prueba (V22) -----------------------------------------------------

    @Test
    @DisplayName("Aprobado y con PDF: sin prueba de pago es por confirmar, con prueba es deuda")
    void pruebaDePago() throws Exception {
        anticipo(1).aprobado().conPdf().guardar();
        anticipo(2).aprobado().conPdf().conConstancia().guardar();
        anticipo(3).aprobado().conPdf().guardar();
        anticipo(4).aprobado().conPdf().guardar();
        sql("INSERT INTO documento (anticipo_sp_id, origen, tipo, nombre, subido_en_etapa)"
                + " VALUES (3, 'SHAREPOINT', 'CONSTANCIA', 'constancia.pdf', 'RENDIDOR')");
        sql("INSERT INTO confirmacion_pago (anticipo_sp_id, tipo, confirmado_por) VALUES (4, 'CONFIRMADO', 'x@dpworld.com')");

        assertThat(situacion(1)).isEqualTo("PAGO_POR_CONFIRMAR");
        assertThat(situacion(2)).as("constancia_enviada").isEqualTo("PENDIENTE_FACTURA");
        assertThat(situacion(3)).as("constancia adjunta").isEqualTo("PENDIENTE_FACTURA");
        assertThat(situacion(4)).as("confirmado por una persona").isEqualTo("PENDIENTE_FACTURA");
    }

    @Test
    @DisplayName("Ya no existe el pago supuesto: la tabla solo admite confirmaciones (V22)")
    void sinPagoSupuesto() {
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> {
            anticipo(1).aprobado().conPdf().guardar();
            sql("INSERT INTO confirmacion_pago (anticipo_sp_id, tipo) VALUES (1, 'SUPUESTO')");
        }).hasMessageContaining("confirmacion_pago");
    }

    // --- Anticipo directo (V25) ------------------------------------------------------------

    @Test
    @DisplayName("Un directo con la factura no es deuda mientras espera a Costos")
    void directo() throws Exception {
        anticipo(1).aprobado().tipo("Anticipo directo").conFactura().guardar();
        anticipo(2).aprobado().conPdf().conConstancia().tipo("Anticipo directo").conFactura().guardar();
        assertThat(situacion(1)).as("sin PDF").isEqualTo("APROBADO");
        assertThat(situacion(2)).as("con PDF, aun Pendiente").isEqualTo("EN_VALIDACION");
    }

    // --- Rendido parcial (V27) -------------------------------------------------------------

    @Test
    @DisplayName("Un saldo de particion esta pagado y su plazo corre desde la particion")
    void saldoDeParticion() throws Exception {
        Instant registro = Instant.now().minus(40, ChronoUnit.DAYS);
        anticipo(1).estado("Enviado a costos").aprobado().conPdf().fecha(registro).guardar();
        // El saldo es copia del original: misma Fecha, sin constancia propia.
        anticipo(2).aprobado().conPdf().fecha(registro).guardar();
        sql("INSERT INTO particion (raiz_codigo, original_sp_id, saldo_sp_id, importe_antes, importe_rendido,"
                + " importe_saldo, codigo_original_despues, codigo_saldo, estado, creado_por)"
                + " VALUES ('VB1-09-26', 1, 2, 100, 60, 40, 'VB1-09-26-1', 'VB1-09-26-2', 'COMPLETA', 'x@dpworld.com')");

        assertThat(situacion(2)).as("pagado aunque no tenga constancia propia").isEqualTo("PENDIENTE_FACTURA");
        Instant plazo = inicioPlazo(2);
        assertThat(plazo).as("plazo nuevo, no la Fecha de hace 40 dias").isAfter(Instant.now().minus(1, ChronoUnit.MINUTES));
        // Postgres guarda microsegundos redondeando: se compara al milisegundo.
        assertThat(inicioPlazo(1)).as("el resto sigue contando desde su Fecha")
                .isCloseTo(registro, org.assertj.core.api.Assertions.within(1, ChronoUnit.MILLIS));
    }

    @Test
    @DisplayName("Una particion tiene que cuadrar: rendido + saldo = importe")
    void particionCuadra() {
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> sql(
                "INSERT INTO particion (raiz_codigo, original_sp_id, importe_antes, importe_rendido, importe_saldo,"
                + " codigo_original_despues, codigo_saldo, creado_por)"
                + " VALUES ('X', 1, 100, 60, 30, 'X-1', 'X-2', 'x@dpworld.com')"))
                .hasMessageContaining("importes_cuadran");
    }

    // --- Utilidades --------------------------------------------------------------------------

    private static String situacion(long id) throws Exception {
        return valor("SELECT situacion FROM v_situacion_anticipo WHERE sp_id = " + id);
    }

    private static boolean pagoPorConfirmar(long id) throws Exception {
        try (Statement s = db.createStatement();
             ResultSet r = s.executeQuery("SELECT pago_por_confirmar FROM v_situacion_anticipo WHERE sp_id = " + id)) {
            r.next();
            return r.getBoolean(1);
        }
    }

    private static Instant inicioPlazo(long id) throws Exception {
        try (Statement s = db.createStatement();
             ResultSet r = s.executeQuery("SELECT inicio_plazo FROM v_situacion_anticipo WHERE sp_id = " + id)) {
            r.next();
            return r.getTimestamp(1).toInstant();
        }
    }

    private static String valor(String consulta) throws Exception {
        try (Statement s = db.createStatement(); ResultSet r = s.executeQuery(consulta)) {
            assertThat(r.next()).as("sin fila para: " + consulta).isTrue();
            return r.getString(1);
        }
    }

    private static void sql(String sentencia) throws Exception {
        try (Statement s = db.createStatement()) {
            s.execute(sentencia);
        }
    }

    private static Fila anticipo(long id) {
        return new Fila(id);
    }

    /** Un anticipo del espejo con solo lo que importa para su situacion. */
    private static final class Fila {
        private final long id;
        private String estado = "Pendiente";
        private String statusAprob = "Pending Approval";
        private boolean pdf;
        private boolean constancia;
        private boolean factura;
        private String tipo;
        private Instant fecha = Instant.now();

        Fila(long id) {
            this.id = id;
        }

        Fila estado(String e) { this.estado = e; return this; }
        Fila statusAprob(String s) { this.statusAprob = s; return this; }
        Fila aprobado() { this.statusAprob = "Approved"; return this; }
        Fila conPdf() { this.pdf = true; return this; }
        Fila conConstancia() { this.constancia = true; return this; }
        Fila conFactura() { this.factura = true; return this; }
        Fila tipo(String t) { this.tipo = t; return this; }
        Fila fecha(Instant f) { this.fecha = f; return this; }

        void guardar() throws Exception {
            try (PreparedStatement p = db.prepareStatement("""
                    INSERT INTO anticipo (sp_id, estado, status_aprob, pdf_generado, constancia_enviada,
                                          factura_subida, tipo_anticipo, fecha)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                    """)) {
                p.setLong(1, id);
                p.setString(2, estado);
                p.setString(3, statusAprob);
                p.setBoolean(4, pdf);
                p.setBoolean(5, constancia);
                p.setBoolean(6, factura);
                p.setString(7, tipo);
                p.setTimestamp(8, java.sql.Timestamp.from(fecha));
                p.executeUpdate();
            }
        }
    }
}
