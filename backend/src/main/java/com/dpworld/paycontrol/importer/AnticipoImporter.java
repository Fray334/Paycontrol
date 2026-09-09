package com.dpworld.paycontrol.importer;

import com.dpworld.paycontrol.config.PaycontrolProperties;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Carga el historico de 'ANTICIPOS_Pruebas power apps.csv' en el espejo local.
 *
 * <p>Sirve para arrancar con datos reales sin depender de credenciales de Microsoft, y para
 * que la regla de pendientes de rendicion opere desde el primer dia sobre el historico
 * completo en lugar de solo sobre lo que se registre de aqui en adelante.
 *
 * <p>La importacion es idempotente: se identifica por el ID de SharePoint, de modo que
 * repetirla actualiza en vez de duplicar.
 */
@Component
public class AnticipoImporter {

    private static final Logger log = LoggerFactory.getLogger(AnticipoImporter.class);
    private static final int LOTE = 500;

    /**
     * SharePoint exporta la fecha en formato estadounidense de 12 horas ("7/1/2025 8:35 AM"),
     * sin zona. Se interpreta en la zona de operacion y se guarda en UTC.
     */
    private static final DateTimeFormatter FORMATO_CSV = new DateTimeFormatterBuilder()
            .parseCaseInsensitive()
            .appendPattern("M/d/yyyy h:mm a")
            .toFormatter(Locale.ENGLISH);

    private final JdbcClient jdbc;
    private final ZoneId zona;

    public AnticipoImporter(JdbcClient jdbc, PaycontrolProperties props) {
        this.jdbc = jdbc;
        this.zona = ZoneId.of(props.rules().zonaHoraria());
    }

    public record Resumen(int leidos, int importados, int omitidos) {
    }

    @Transactional
    public Resumen importar(Path csv) throws IOException {
        List<Map<String, String>> filas = CsvReader.leer(csv);
        log.info("Leidas {} filas de {}", filas.size(), csv.getFileName());

        int importados = 0;
        int omitidos = 0;
        int enLote = 0;

        for (Map<String, String> fila : filas) {
            String idTexto = CsvReader.valor(fila, "ID");
            if (idTexto == null || !idTexto.matches("\\d+")) {
                omitidos++;
                continue;
            }
            try {
                insertar(Long.parseLong(idTexto), fila);
                importados++;
                if (++enLote >= LOTE) {
                    log.info("Importados {} anticipos...", importados);
                    enLote = 0;
                }
            } catch (Exception e) {
                omitidos++;
                // Se registra la causa raiz, no el envoltorio de Spring: "bad SQL grammar" por si
                // solo no dice nada, mientras que el mensaje del driver identifica el problema.
                log.warn("No se pudo importar el anticipo {}: {}", idTexto, causaRaiz(e));
            }
        }

        Resumen resumen = new Resumen(filas.size(), importados, omitidos);
        log.info("Importacion de anticipos finalizada: {}", resumen);
        return resumen;
    }

    private void insertar(long spId, Map<String, String> fila) {
        jdbc.sql("""
                        INSERT INTO anticipo (
                            sp_id, titulo, email_usuario, fecha, solicitante, concepto,
                            razon_social, ruc_beneficiario, moneda, importe, cuenta_corriente,
                            tipo_operacion, referencia_bl, referencia_bk, cliente,
                            factura_subida, pdf_generado, constancia_enviada, integral,
                            codigo_anticipo, n_factura, estado, observaciones, asume_logistics,
                            tipo_anticipo, status_aprob, decision_tomada, area_general, area,
                            email_agencia, adjuntos_count, sp_created, sp_modified, sincronizado_en)
                        VALUES (
                            :spId, :titulo, :emailUsuario, :fecha, :solicitante, :concepto,
                            :razonSocial, :ruc, :moneda, :importe, :cuenta,
                            :tipoOperacion, :bl, :bk, :cliente,
                            :facturaSubida, :pdfGenerado, :constanciaEnviada, :integral,
                            :codigo, :nFactura, :estado, :observaciones, :asumeLogistics,
                            :tipoAnticipo, :statusAprob, :decision, :areaGeneral, :area,
                            :emailAgencia, :adjuntos, :creado, :modificado, NOW())
                        ON CONFLICT (sp_id) DO UPDATE SET
                            factura_subida = EXCLUDED.factura_subida,
                            n_factura = EXCLUDED.n_factura,
                            estado = EXCLUDED.estado,
                            observaciones = EXCLUDED.observaciones,
                            status_aprob = EXCLUDED.status_aprob,
                            decision_tomada = EXCLUDED.decision_tomada,
                            integral = EXCLUDED.integral,
                            codigo_anticipo = EXCLUDED.codigo_anticipo,
                            adjuntos_count = EXCLUDED.adjuntos_count,
                            sp_modified = EXCLUDED.sp_modified,
                            sincronizado_en = NOW(),
                            actualizado_en = NOW()
                        """)
                .param("spId", spId)
                .param("titulo", CsvReader.valor(fila, "Título"))
                .param("emailUsuario", minusculas(CsvReader.valor(fila, "Email_usuario")))
                .param("fecha", fecha(fila, "Fecha"))
                .param("solicitante", CsvReader.valor(fila, "Solicitante"))
                .param("concepto", CsvReader.valor(fila, "Concepto"))
                .param("razonSocial", CsvReader.valor(fila, "Razon Social Beneficiario"))
                .param("ruc", CsvReader.valor(fila, "Ruc Beneficiario"))
                .param("moneda", CsvReader.valor(fila, "Moneda"))
                .param("importe", decimal(CsvReader.valor(fila, "Importe")))
                .param("cuenta", CsvReader.valor(fila, "Cuenta Corriente"))
                .param("tipoOperacion", CsvReader.valor(fila, "Tipo_de_operacion"))
                .param("bl", CsvReader.valor(fila, "BL"))
                .param("bk", CsvReader.valor(fila, "BK"))
                .param("cliente", CsvReader.valor(fila, "Cliente"))
                .param("facturaSubida", booleano(CsvReader.valor(fila, "factura_subida")))
                .param("pdfGenerado", booleano(CsvReader.valor(fila, "pdf_generado")))
                .param("constanciaEnviada", booleano(CsvReader.valor(fila, "constancia_enviada")))
                .param("integral", CsvReader.valor(fila, "Integral"))
                .param("codigo", CsvReader.valor(fila, "Código Anticipo"))
                .param("nFactura", CsvReader.valor(fila, "N Factura"))
                .param("estado", CsvReader.valor(fila, "Estado"))
                .param("observaciones", CsvReader.valor(fila, "Observaciones"))
                .param("asumeLogistics", CsvReader.valor(fila, "Asume_Logistics"))
                .param("tipoAnticipo", CsvReader.valor(fila, "Tipo_anticipo"))
                .param("statusAprob", CsvReader.valor(fila, "Status_aprob"))
                .param("decision", entero(CsvReader.valor(fila, "decision_tomada")))
                .param("areaGeneral", CsvReader.valor(fila, "Area_general"))
                .param("area", CsvReader.valor(fila, "Area"))
                .param("emailAgencia", minusculas(CsvReader.valor(fila, "Email_agencia")))
                .param("adjuntos", entero(CsvReader.valor(fila, "Datos adjuntos")) == null
                        ? 0 : entero(CsvReader.valor(fila, "Datos adjuntos")))
                .param("creado", fecha(fila, "Creado"))
                .param("modificado", fecha(fila, "Modificado"))
                .update();
    }

    private static String causaRaiz(Throwable e) {
        Throwable actual = e;
        while (actual.getCause() != null && actual.getCause() != actual) {
            actual = actual.getCause();
        }
        return actual.getClass().getSimpleName() + ": " + actual.getMessage();
    }

    /**
     * Devuelve {@link java.sql.Timestamp} y no {@link Instant} de forma deliberada: el driver
     * de PostgreSQL no sabe inferir el tipo SQL de un java.time.Instant en setObject y hace
     * fallar la sentencia completa.
     */
    private java.sql.Timestamp fecha(Map<String, String> fila, String columna) {
        String valor = CsvReader.valor(fila, columna);
        if (valor == null) {
            return null;
        }
        try {
            // El export usa espacio duro entre la hora y AM/PM en algunos entornos.
            String normalizado = valor.replace(' ', ' ').replaceAll("\\s+", " ").trim();
            Instant instante = LocalDateTime.parse(normalizado, FORMATO_CSV).atZone(zona).toInstant();
            return java.sql.Timestamp.from(instante);
        } catch (Exception e) {
            log.debug("Fecha no reconocida en la columna {}: '{}'", columna, valor);
            return null;
        }
    }

    /** El export escribe los booleanos como 'Verdadero' / 'False' segun el idioma del sitio. */
    private static boolean booleano(String valor) {
        if (valor == null) {
            return false;
        }
        String v = valor.trim().toLowerCase(Locale.ROOT);
        return v.equals("verdadero") || v.equals("true") || v.equals("si") || v.equals("sí") || v.equals("1");
    }

    private static BigDecimal decimal(String valor) {
        if (valor == null) {
            return null;
        }
        try {
            return new BigDecimal(valor.replace(",", "").trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static Integer entero(String valor) {
        if (valor == null) {
            return null;
        }
        try {
            return Integer.valueOf(valor.replace(",", "").trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String minusculas(String valor) {
        return valor == null ? null : valor.toLowerCase(Locale.ROOT);
    }
}
