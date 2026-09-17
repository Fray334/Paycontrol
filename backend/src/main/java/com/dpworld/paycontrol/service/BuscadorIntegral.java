package com.dpworld.paycontrol.service;

import com.dpworld.paycontrol.graph.ExcelIntegralClient;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Obtiene todos los Integrales de un anticipo a partir de sus columnas Referencia y REFERENCIA_BK.
 *
 * <p>Separa cada columna en documentos con {@link ReferenciasDocumento}, localiza cada uno en el
 * cubo con {@link ExcelIntegralClient} y reune los Integrales encontrados, sin repetir, en el
 * orden en que aparecen los documentos. La columna del tipo de operacion va primero (BK en
 * exportacion, BL en el resto), pero siempre se miran las dos y las dos hojas.
 */
@Service
public class BuscadorIntegral {

    private static final Logger log = LoggerFactory.getLogger(BuscadorIntegral.class);

    /** Largo de la columna de texto de una linea de SharePoint. */
    static final int LARGO_MAXIMO = 255;

    /** Si algo no aparece y el indice tiene mas que esto, se relee: el BL pudo llegar despues. */
    private static final Duration RECARGA_SI_FALTA = Duration.ofMinutes(2);

    private final ExcelIntegralClient excel;

    public BuscadorIntegral(ExcelIntegralClient excel) {
        this.excel = excel;
    }

    /** Un documento encontrado. {@code buscado} difiere de {@code documento} si se hallo sin prefijo. */
    public record Coincidencia(String documento, String buscado, String integral, String hoja) {

        public String describir() {
            return documento + (buscado.equals(documento) ? "" : " (como " + buscado + ")")
                    + " → " + integral + " · " + hoja;
        }
    }

    public record Resultado(List<Coincidencia> coincidencias, List<String> sinCoincidencia) {

        /** Integrales distintos en el orden de los documentos. */
        public List<String> integrales() {
            LinkedHashSet<String> distintos = new LinkedHashSet<>();
            coincidencias.forEach(c -> distintos.add(c.integral()));
            return List.copyOf(distintos);
        }
    }

    /** Lo que muestra el probador del panel: como se leyo el texto y que se encontro. */
    public record Prueba(List<ReferenciasDocumento.Segmento> segmentos, List<Coincidencia> coincidencias,
                         List<String> sinCoincidencia, String integral, Instant indiceCargadoEn) {
    }

    public boolean habilitado() {
        return excel.habilitado();
    }

    /** Relee el cubo. Verdadero si hay un indice utilizable despues (nuevo o el anterior). */
    public boolean prepararIndice() {
        return excel.recargar() || excel.disponible();
    }

    /**
     * @param permitirRecarga si algun documento no aparece, relee el cubo una vez cuando el indice
     *                        tiene mas de dos minutos. Una pasada masiva lo desactiva: ya lo leyo
     *                        al empezar y recargarlo por cada fallo solo la haria lenta.
     */
    public Resultado buscar(String bl, String bk, boolean exportacion, boolean permitirRecarga) {
        List<ReferenciasDocumento.Segmento> segmentos = segmentos(bl, bk, exportacion);
        if (segmentos.isEmpty() || !excel.habilitado()) {
            return new Resultado(List.of(), List.of());
        }
        Resultado resultado = intentar(segmentos, exportacion);
        if (permitirRecarga && !resultado.sinCoincidencia().isEmpty()
                && excel.recargarSiAntiguo(RECARGA_SI_FALTA)) {
            resultado = intentar(segmentos, exportacion);
        }
        return resultado;
    }

    public Prueba probar(String bl, String bk, boolean exportacion) {
        Resultado r = buscar(bl, bk, exportacion, true);
        return new Prueba(segmentos(bl, bk, exportacion), r.coincidencias(), r.sinCoincidencia(),
                unir(r.integrales()), excel.cargadoEn());
    }

    private static List<ReferenciasDocumento.Segmento> segmentos(String bl, String bk, boolean exportacion) {
        return exportacion ? ReferenciasDocumento.analizar(bk, bl) : ReferenciasDocumento.analizar(bl, bk);
    }

    private Resultado intentar(List<ReferenciasDocumento.Segmento> segmentos, boolean exportacion) {
        List<Coincidencia> coincidencias = new ArrayList<>();
        List<String> faltan = new ArrayList<>();
        for (ReferenciasDocumento.Segmento s : segmentos) {
            List<Coincidencia> propias = new ArrayList<>();
            List<String> faltanPropias = new ArrayList<>();
            for (ReferenciasDocumento.Documento d : s.documentos()) {
                localizar(d, exportacion).ifPresentOrElse(propias::add, () -> faltanPropias.add(d.referencia()));
            }
            // El valor sin partir solo cuenta si ningun trozo aparecio: si aparecio alguno, partir
            // era lo correcto y el entero no es un documento.
            if (propias.isEmpty() && s.respaldo() != null) {
                Optional<Coincidencia> entero = localizar(s.respaldo(), exportacion);
                if (entero.isPresent()) {
                    propias.add(entero.get());
                    faltanPropias.clear();
                }
            }
            coincidencias.addAll(propias);
            faltan.addAll(faltanPropias);
        }
        return new Resultado(List.copyOf(coincidencias), List.copyOf(faltan));
    }

    private Optional<Coincidencia> localizar(ReferenciasDocumento.Documento documento, boolean exportacion) {
        for (String variante : documento.variantes()) {
            Optional<ExcelIntegralClient.Encontrado> e = excel.localizar(variante, exportacion);
            if (e.isPresent()) {
                return Optional.of(new Coincidencia(documento.referencia(), variante, e.get().integral(), e.get().hoja()));
            }
        }
        return Optional.empty();
    }

    /** Une con " - ", como se escriben los documentos, sin pasar del largo de la columna. */
    public static String unir(List<String> integrales) {
        StringBuilder sb = new StringBuilder();
        for (String integral : integrales) {
            String siguiente = sb.isEmpty() ? integral : sb + " - " + integral;
            if (siguiente.length() > LARGO_MAXIMO) {
                log.warn("Los Integrales no caben en la columna ({} caracteres); se omiten desde {}",
                        LARGO_MAXIMO, integral);
                break;
            }
            sb.setLength(0);
            sb.append(siguiente);
        }
        return sb.toString();
    }
}
