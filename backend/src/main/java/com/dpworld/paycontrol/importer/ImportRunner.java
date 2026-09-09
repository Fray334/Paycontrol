package com.dpworld.paycontrol.importer;

import java.nio.file.Files;
import java.nio.file.Path;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * Carga inicial de datos desde los CSV exportados de SharePoint.
 *
 * <p>Se ejecuta solo cuando se arranca explicitamente con {@code --paycontrol.import.enabled=true}.
 * Es una operacion puntual de puesta en marcha, no algo que deba correr en cada despliegue:
 * a partir de ahi el estado se mantiene con la sincronizacion incremental.
 *
 * <pre>
 * ./mvnw spring-boot:run -Dspring-boot.run.arguments="\
 *     --paycontrol.import.enabled=true \
 *     --paycontrol.import.directorio=C:/Apps/Paycontrol"
 * </pre>
 */
@Component
@ConditionalOnProperty(name = "paycontrol.import.enabled", havingValue = "true")
public class ImportRunner implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(ImportRunner.class);

    private static final String CSV_CUENTAS = "LISTA DE CUENTAS BANCARIAS.csv";
    private static final String CSV_ANTICIPOS = "ANTICIPOS_Pruebas power apps.csv";

    private final CatalogoImporter catalogos;
    private final AnticipoImporter anticipos;
    private final String directorio;

    public ImportRunner(CatalogoImporter catalogos,
                        AnticipoImporter anticipos,
                        org.springframework.core.env.Environment env) {
        this.catalogos = catalogos;
        this.anticipos = anticipos;
        this.directorio = env.getProperty("paycontrol.import.directorio", ".");
    }

    @Override
    public void run(ApplicationArguments args) throws Exception {
        Path base = Path.of(directorio);
        log.info("=== Importacion inicial desde {} ===", base.toAbsolutePath());

        Path cuentas = base.resolve(CSV_CUENTAS);
        if (Files.exists(cuentas)) {
            CatalogoImporter.Resumen resumen = catalogos.importar(cuentas);
            log.info("Catalogos: {} beneficiarios, {} ejecutivos, {} clientes, {} lineas de budget, "
                            + "correlativo FFWW en {}",
                    resumen.beneficiarios(), resumen.ejecutivos(), resumen.clientes(),
                    resumen.lineasBudget(), resumen.correlativoFfww());
        } else {
            log.warn("No se encontro {}; se omite la importacion de catalogos", cuentas);
        }

        Path historico = base.resolve(CSV_ANTICIPOS);
        if (Files.exists(historico)) {
            AnticipoImporter.Resumen resumen = anticipos.importar(historico);
            log.info("Anticipos: {} importados de {} leidos ({} omitidos)",
                    resumen.importados(), resumen.leidos(), resumen.omitidos());
        } else {
            log.warn("No se encontro {}; se omite la importacion del historico", historico);
        }

        log.info("=== Importacion inicial finalizada ===");
        log.info("Los ejecutivos quedan sin correo: el CSV exporta Aprobador_claims como nombre "
                + "para mostrar. Complete los correos con el endpoint de administracion o "
                + "directamente en la tabla 'ejecutivo' antes de operar la cadena de aprobacion.");
    }
}
