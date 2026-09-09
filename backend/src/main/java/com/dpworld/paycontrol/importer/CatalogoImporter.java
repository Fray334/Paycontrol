package com.dpworld.paycontrol.importer;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Convierte 'LISTA DE CUENTAS BANCARIAS.csv' en catalogos normalizados.
 *
 * <p>Esa lista de SharePoint no es una tabla: apila ocho catalogos independientes en las
 * columnas de una misma hoja, sin coherencia entre filas. La fila 1 puede tener un
 * beneficiario, un ejecutivo y un cliente que no guardan ninguna relacion entre si. Este
 * importador separa cada columna en la entidad que le corresponde.
 *
 * <p>Solo tres bloques son coherentes por fila y se importan como tales:
 * <ul>
 *   <li>titulo + Ruc_Beneficiario + Cuenta_Bancaria_Registrada + moneda &rarr; beneficiario;</li>
 *   <li>Ejecutivos + Aprobador_claims + dry-reefer &rarr; ejecutivo;</li>
 *   <li>fila con ID 1, columna Ruc_cliente &rarr; correlativo FFWW.</li>
 * </ul>
 */
@Component
public class CatalogoImporter {

    private static final Logger log = LoggerFactory.getLogger(CatalogoImporter.class);

    private final JdbcClient jdbc;

    public CatalogoImporter(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public record Resumen(int beneficiarios, int ejecutivos, int clientes, int lineasBudget,
                          int proveedores, int arrumajes, long correlativoFfww) {
    }

    @Transactional
    public Resumen importar(Path csv) throws IOException {
        List<Map<String, String>> filas = CsvReader.leer(csv);
        log.info("Leidas {} filas de {}", filas.size(), csv.getFileName());

        int beneficiarios = 0;
        int ejecutivos = 0;
        int clientes = 0;
        int lineas = 0;
        int proveedores = 0;
        int arrumajes = 0;
        long correlativo = 0;

        for (Map<String, String> fila : filas) {
            String spId = CsvReader.valor(fila, "ID");

            if (insertarBeneficiario(fila, spId)) {
                beneficiarios++;
            }
            if (insertarEjecutivo(fila, spId)) {
                ejecutivos++;
            }
            if (insertarValor("CLIENTE", CsvReader.valor(fila, "Cliente_4"))) {
                clientes++;
            }
            if (insertarValor("LINEA_BUDGET", CsvReader.valor(fila, "Linea_budget"))) {
                lineas++;
            }
            if (insertarValor("PROVEEDOR_TRANSPORTE", CsvReader.valor(fila, "Proveedor_transporte"))) {
                proveedores++;
            }
            if (insertarValor("CLIENTE_ARRUMAJE", CsvReader.valor(fila, "Clientes_arrumaje"))) {
                arrumajes++;
            }

            // El correlativo FFWW vive en la fila 1, en una columna llamada Ruc_cliente.
            if ("1".equals(spId)) {
                String valor = CsvReader.valor(fila, "Ruc_cliente");
                if (valor != null && valor.matches("\\d+")) {
                    correlativo = Long.parseLong(valor);
                    jdbc.sql("UPDATE secuencia SET valor = :v, actualizado_en = NOW() WHERE clave = 'FFWW_PC'")
                            .param("v", correlativo)
                            .update();
                }
            }
        }

        Resumen resumen = new Resumen(beneficiarios, ejecutivos, clientes, lineas, proveedores,
                arrumajes, correlativo);
        log.info("Catalogos importados: {}", resumen);
        return resumen;
    }

    private boolean insertarBeneficiario(Map<String, String> fila, String spId) {
        String titulo = CsvReader.valor(fila, "titulo");
        if (titulo == null) {
            return false;
        }
        // ON CONFLICT resuelve los titulos duplicados del origen: en la Power App el LookUp
        // se quedaba con el primero y podia devolver el RUC de otro beneficiario.
        int filas = jdbc.sql("""
                        INSERT INTO beneficiario (sp_item_id, titulo, ruc, cuenta_bancaria, moneda)
                        VALUES (:spId, :titulo, :ruc, :cuenta, :moneda)
                        ON CONFLICT (LOWER(TRIM(titulo))) DO UPDATE SET
                            ruc = COALESCE(EXCLUDED.ruc, beneficiario.ruc),
                            cuenta_bancaria = COALESCE(EXCLUDED.cuenta_bancaria, beneficiario.cuenta_bancaria),
                            moneda = COALESCE(EXCLUDED.moneda, beneficiario.moneda),
                            actualizado_en = NOW()
                        """)
                .param("spId", spId == null ? null : Long.valueOf(spId))
                .param("titulo", titulo)
                .param("ruc", CsvReader.valor(fila, "Ruc_Beneficiario"))
                .param("cuenta", CsvReader.valor(fila, "Cuenta_Bancaria_Registrada"))
                .param("moneda", CsvReader.valor(fila, "moneda"))
                .update();
        return filas > 0;
    }

    private boolean insertarEjecutivo(Map<String, String> fila, String spId) {
        String nombre = CsvReader.valor(fila, "Ejecutivos");
        String areaClave = CsvReader.valor(fila, "dry-reefer");
        if (nombre == null || areaClave == null) {
            return false;
        }
        // El CSV no trae el correo: la columna Aprobador_claims se exporto como nombre para
        // mostrar. Se deja en null y lo completa despues EjecutivoEmailResolver contra Graph.
        int filas = jdbc.sql("""
                        INSERT INTO ejecutivo (sp_item_id, nombre, email, area_clave)
                        VALUES (:spId, :nombre, NULL, :area)
                        ON CONFLICT (LOWER(TRIM(nombre)), area_clave) DO NOTHING
                        """)
                .param("spId", spId == null ? null : Long.valueOf(spId))
                .param("nombre", nombre)
                .param("area", areaClave.toUpperCase(Locale.ROOT))
                .update();
        return filas > 0;
    }

    private boolean insertarValor(String tipo, String valor) {
        if (valor == null) {
            return false;
        }
        int filas = jdbc.sql("""
                        INSERT INTO catalogo_valor (tipo, valor) VALUES (:tipo, :valor)
                        ON CONFLICT (tipo, LOWER(TRIM(valor))) DO NOTHING
                        """)
                .param("tipo", tipo)
                .param("valor", valor)
                .update();
        return filas > 0;
    }
}
