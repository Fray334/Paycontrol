package com.dpworld.paycontrol.service;

import com.dpworld.paycontrol.graph.SharePointListClient;
import com.dpworld.paycontrol.repo.CatalogoRepository;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Genera el codigo de anticipo, replicando la logica del flujo 'Solicitud de anticipo 1.0'.
 *
 * <p>Existen dos formatos:
 * <ul>
 *   <li>FFWW: {@code FFWD-PC} + correlativo global de 4 digitos. El contador vive en
 *       SharePoint, en el elemento 1 de LISTA DE CUENTAS BANCARIAS, columna Ruc_cliente.</li>
 *   <li>Resto: iniciales del concepto + ID del elemento con 4 digitos + {@code -MM-yy}.</li>
 * </ul>
 *
 * <p>El correlativo FFWW se serializa con un advisory lock de Postgres. En la version Power
 * Automate, dos solicitudes simultaneas leian el mismo valor y generaban codigos duplicados;
 * el bloqueo cierra esa ventana.
 */
@Service
public class CodigoAnticipoService {

    private static final Logger log = LoggerFactory.getLogger(CodigoAnticipoService.class);

    /** Identificador arbitrario pero estable para el advisory lock del correlativo FFWW. */
    private static final long LOCK_FFWW = 815_231_001L;

    private static final DateTimeFormatter MES_ANIO = DateTimeFormatter.ofPattern("MM-yy");
    private static final String CLAVE_FFWW = "FFWW";

    private final CatalogoRepository catalogos;
    private final SharePointListClient listClient;
    private final JdbcClient jdbc;
    private final ZoneId zona;

    public CodigoAnticipoService(CatalogoRepository catalogos,
                                 SharePointListClient listClient,
                                 JdbcClient jdbc,
                                 com.dpworld.paycontrol.config.PaycontrolProperties props) {
        this.catalogos = catalogos;
        this.listClient = listClient;
        this.jdbc = jdbc;
        this.zona = ZoneId.of(props.rules().zonaHoraria());
    }

    /**
     * @param areaGeneralClave clave del area general (FFWW recibe tratamiento propio)
     * @param concepto concepto elegido por el usuario
     * @param areaEtiqueta subarea, usada como respaldo cuando el concepto no aporta iniciales
     * @param spItemId ID que SharePoint asigno al elemento
     */
    public String generar(String areaGeneralClave, String concepto, String areaEtiqueta, long spItemId) {
        if (CLAVE_FFWW.equalsIgnoreCase(areaGeneralClave)) {
            return generarFfww();
        }
        String iniciales = inicialesDe(areaGeneralClave, concepto, areaEtiqueta);
        String mesAnio = LocalDate.now(zona).format(MES_ANIO);
        return iniciales + String.format("%04d", spItemId) + "-" + mesAnio;
    }

    /**
     * Deriva las iniciales. Prioridad: tabla concepto_inicial, luego las declaradas en el
     * catalogo de conceptos y, por ultimo, las dos primeras letras.
     */
    String inicialesDe(String areaGeneralClave, String concepto, String areaEtiqueta) {
        if (concepto != null && !concepto.isBlank()) {
            var porTabla = catalogos.inicialesDeConcepto(concepto);
            if (porTabla.isPresent()) {
                return porTabla.get();
            }
            var delCatalogo = catalogos.concepto(areaGeneralClave, concepto);
            if (delCatalogo.isPresent() && delCatalogo.get().iniciales() != null
                    && !delCatalogo.get().iniciales().isBlank()) {
                return delCatalogo.get().iniciales();
            }
        }

        // Respaldo identico al del flujo: dos primeras letras del concepto, o del area
        // cuando el area general no es Servicios Logisticos Integrales ni Costos.
        String base = concepto;
        boolean usaConcepto = "SERVICIOS_LOGISTICOS_INTEGRALES".equalsIgnoreCase(areaGeneralClave)
                || "COSTOS".equalsIgnoreCase(areaGeneralClave);
        if (!usaConcepto && areaEtiqueta != null && !areaEtiqueta.isBlank()) {
            base = areaEtiqueta;
        }
        if (base == null || base.isBlank()) {
            return "XX";
        }
        String limpio = base.trim();
        return limpio.substring(0, Math.min(2, limpio.length())).toUpperCase(Locale.ROOT);
    }

    /**
     * Incrementa el correlativo FFWW y devuelve el codigo. El advisory lock se libera al
     * cerrar la transaccion, de modo que dos peticiones concurrentes se serializan.
     */
    @Transactional
    public String generarFfww() {
        jdbc.sql("SELECT pg_advisory_xact_lock(:clave)").param("clave", LOCK_FFWW).query(Object.class).optional();

        long actual = leerContadorSharePoint();
        long siguiente = actual + 1;

        listClient.actualizarCuenta(1L, java.util.Map.of("Ruc_cliente", String.valueOf(siguiente)));
        jdbc.sql("UPDATE secuencia SET valor = :v, actualizado_en = NOW() WHERE clave = 'FFWW_PC'")
                .param("v", siguiente)
                .update();

        String codigo = "FFWD-PC" + String.format("%04d", siguiente);
        log.info("Correlativo FFWW asignado: {}", codigo);
        return codigo;
    }

    /** El contador vive en SharePoint para no divergir de la Power App de aprobacion. */
    private long leerContadorSharePoint() {
        JsonNode item = listClient.obtenerCuenta(1L);
        String valor = item == null ? null : item.path("fields").path("Ruc_cliente").asText(null);
        if (valor == null || valor.isBlank()) {
            log.warn("El correlativo FFWW en SharePoint esta vacio; se reanuda desde el valor local");
            return jdbc.sql("SELECT valor FROM secuencia WHERE clave = 'FFWW_PC'")
                    .query(Long.class)
                    .optional()
                    .orElse(0L);
        }
        try {
            return Long.parseLong(valor.trim());
        } catch (NumberFormatException e) {
            throw new IllegalStateException(
                    "El correlativo FFWW en SharePoint no es numerico: '" + valor + "'", e);
        }
    }
}
