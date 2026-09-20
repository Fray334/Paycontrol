package com.dpworld.paycontrol.service;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;

/**
 * Deja la rendicion siempre con la misma materia prima: una lista de PDF.
 *
 * <p>Quien rinde sube lo que tiene a mano: un PDF por factura, un PDF con varias facturas
 * paginadas, o un comprimido con todo dentro —y a menudo las tres cosas a la vez—. El modelo
 * solo lee PDF, asi que aqui se abre el comprimido y se saca cada PDF; las facturas que van
 * juntas dentro de un mismo PDF las separa despues el modelo, no este codigo.
 *
 * <p>Abrir un archivo que envia el usuario es una superficie de ataque, asi que se abre con
 * limites: numero de entradas, tamano de cada una, tamano total ya descomprimido (una «bomba
 * zip» ocupa poco y se expande a gigabytes) y nada de comprimidos dentro de comprimidos. Del
 * nombre de cada entrada se usa solo la ultima parte, para que una ruta como
 * {@code ../../algo.pdf} no signifique nada.
 */
@Component
public class ExpansorDeFacturas {

    private static final Logger log = LoggerFactory.getLogger(ExpansorDeFacturas.class);

    private static final int MAX_ENTRADAS = 60;
    private static final long MAX_BYTES_DESCOMPRIMIDOS = 120L * 1024 * 1024;

    /** Un PDF listo para leer. {@code contenedor} es el comprimido del que salio, si lo hubo. */
    public record Documento(String nombre, byte[] contenido, String contentType, String contenedor) {
    }

    public record Expansion(List<Documento> documentos, List<String> avisos) {
    }

    /**
     * @param maxBytesPorDocumento tamano maximo de cada PDF resultante
     * @param maxDocumentos        cuantos PDF se admiten en total tras descomprimir
     */
    public Expansion expandir(List<MultipartFile> archivos, long maxBytesPorDocumento, int maxDocumentos) {
        List<Documento> documentos = new ArrayList<>();
        List<String> avisos = new ArrayList<>();

        for (MultipartFile archivo : archivos) {
            byte[] contenido;
            try {
                contenido = archivo.getBytes();
            } catch (IOException e) {
                throw new ReglaNegocioException("No se pudo leer el archivo '" + archivo.getOriginalFilename() + "'");
            }
            String nombre = nombreSimple(archivo.getOriginalFilename());

            if (esPdf(contenido)) {
                documentos.add(new Documento(nombre, contenido, "application/pdf", null));
            } else if (esZip(contenido)) {
                abrirComprimido(nombre, contenido, maxBytesPorDocumento, documentos, avisos);
            } else {
                throw new ReglaNegocioException(
                        "El archivo '" + nombre + "' no es un PDF ni un comprimido (.zip) de PDF");
            }
        }

        if (documentos.isEmpty()) {
            throw new ReglaNegocioException("No se encontró ninguna factura en PDF en lo que adjuntó");
        }
        if (documentos.size() > maxDocumentos) {
            throw new ReglaNegocioException("Se encontraron " + documentos.size()
                    + " facturas en PDF y el máximo por envío es " + maxDocumentos
                    + ". Divida el envío en varias partes.");
        }
        return new Expansion(documentos, avisos);
    }

    private void abrirComprimido(String nombreZip, byte[] contenido, long maxBytesPorDocumento,
                                 List<Documento> documentos, List<String> avisos) {
        long totalDescomprimido = 0;
        int entradas = 0;
        int encontrados = 0;

        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(contenido))) {
            ZipEntry entrada;
            while ((entrada = zip.getNextEntry()) != null) {
                if (++entradas > MAX_ENTRADAS) {
                    avisos.add("El comprimido «" + nombreZip + "» tiene más de " + MAX_ENTRADAS
                            + " elementos; se leyeron los primeros.");
                    break;
                }
                if (entrada.isDirectory()) {
                    continue;
                }
                String nombre = nombreSimple(entrada.getName());
                if (nombre.isBlank()) {
                    continue;
                }

                byte[] datos = zip.readNBytes((int) Math.min(maxBytesPorDocumento + 1, Integer.MAX_VALUE));
                totalDescomprimido += datos.length;
                if (totalDescomprimido > MAX_BYTES_DESCOMPRIMIDOS) {
                    throw new ReglaNegocioException("El comprimido «" + nombreZip
                            + "» ocupa demasiado una vez abierto. Envíe las facturas por separado.");
                }
                if (datos.length > maxBytesPorDocumento) {
                    avisos.add("«" + nombre + "» (dentro de «" + nombreZip + "») supera el tamaño permitido y se omitió.");
                    continue;
                }
                if (esZip(datos)) {
                    avisos.add("«" + nombre + "» es otro comprimido dentro de «" + nombreZip
                            + "»; no se abre. Descomprímalo usted y vuelva a enviarlo.");
                    continue;
                }
                if (!esPdf(datos)) {
                    avisos.add("«" + nombre + "» (dentro de «" + nombreZip + "») no es un PDF y se omitió.");
                    continue;
                }
                documentos.add(new Documento(nombre, datos, "application/pdf", nombreZip));
                encontrados++;
            }
        } catch (ReglaNegocioException e) {
            throw e;
        } catch (IOException e) {
            throw new ReglaNegocioException("No se pudo abrir el comprimido '" + nombreZip + "'");
        }

        log.info("Comprimido '{}': {} PDF extraidos de {} entradas", nombreZip, encontrados, entradas);
        if (encontrados == 0) {
            avisos.add("El comprimido «" + nombreZip + "» no contenía ninguna factura en PDF.");
        }
    }

    /** Solo la ultima parte del nombre: una ruta dentro del comprimido no debe significar nada. */
    private static String nombreSimple(String nombre) {
        if (nombre == null) {
            return "documento.pdf";
        }
        String limpio = nombre.replace('\\', '/');
        int barra = limpio.lastIndexOf('/');
        if (barra >= 0) {
            limpio = limpio.substring(barra + 1);
        }
        return limpio.trim();
    }

    public static boolean esPdf(byte[] datos) {
        return datos != null && datos.length > 4
                && datos[0] == '%' && datos[1] == 'P' && datos[2] == 'D' && datos[3] == 'F';
    }

    public static boolean esZip(byte[] datos) {
        return datos != null && datos.length > 4
                && datos[0] == 'P' && datos[1] == 'K'
                && (datos[2] == 3 || datos[2] == 5 || datos[2] == 7)
                && (datos[3] == 4 || datos[3] == 6 || datos[3] == 8);
    }
}
