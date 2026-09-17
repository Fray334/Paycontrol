package com.dpworld.paycontrol.service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Separa en BL/BK individuales lo que se escribio en las columnas Referencia y REFERENCIA_BK.
 *
 * <p>No hay un formato: el historico trae los documentos unidos con " - ", con uno o dos
 * espacios, con comas, con "/" o "//", y con guiones sin espacios
 * ({@code 2335351750-6462053350-6462053340}). El guion ademas puede ser parte del propio documento
 * ({@code 074-45871685}, {@code 372-26-02692-372015}, {@code POS2510013AC-B}), asi que no se puede
 * partir por el sin mas.
 *
 * <h2>Criterio para "/" y "-"</h2>
 *
 * Se parte y se mira el largo de cada trozo. Un trozo corto (menos de {@value #MIN_PIEZA}
 * caracteres) no es un documento por si solo: se vuelve a unir con el siguiente, o con el
 * anterior si es el ultimo. Asi {@code 074-45871685} queda entero y {@code 2335351750-6462053350}
 * se separa. Cuando se separa, el valor entero se guarda como respaldo y se busca solo si ninguno
 * de los trozos aparece.
 *
 * <h2>Variante sin prefijo</h2>
 *
 * El cubo guarda algunos BL sin las cuatro letras iniciales de la naviera
 * ({@code COSU6505538830} → {@code 6505538830}, {@code ONEYLIMG16357900} → {@code LIMG16357900}).
 * Cuando un documento empieza por cuatro letras y el resto tiene al menos seis digitos, se prueba
 * tambien sin ellas, siempre despues del valor completo.
 *
 * <p>No modifica nada: SharePoint conserva lo que se escribio. Esto solo decide que buscar.
 */
public final class ReferenciasDocumento {

    /** Trozos mas cortos que esto se consideran parte de un documento con guion o barra. */
    static final int MIN_PIEZA = 6;

    /** Un documento suelto tiene al menos este largo; lo mas corto es ruido ("BL", "Y", "N°"). */
    private static final int MIN_DOCUMENTO = 5;

    private static final Pattern SEPARADORES = Pattern.compile("[\\s,;]+");
    private static final Pattern BORDES = Pattern.compile("^[-/:.#]+|[-/:.#]+$");
    private static final Pattern LINEA_BUDGET = Pattern.compile("^\\d{4}\\.\\d{4}\\..*");
    /** Cuatro letras y despues solo digitos, o cuatro letras y otro codigo de cuatro letras y digitos. */
    private static final Pattern CON_PREFIJO = Pattern.compile("^[A-Z]{4}(\\d{6,}|[A-Z]{4}\\d{6,})$");
    private static final Pattern DIGITO = Pattern.compile("\\d");
    private static final Pattern INTEGRAL = Pattern.compile("[A-Z]\\d{2}-\\d{4,}");

    private static final Set<String> SIN_DATO = Set.of("NO APLICA", "N/A", "NA", "-");

    private ReferenciasDocumento() {
    }

    /** Un documento a buscar y sus variantes, en orden de preferencia. */
    public record Documento(String referencia, List<String> variantes) {
    }

    /**
     * Lo que salio de un trozo del texto. {@code respaldo} es el valor sin partir y solo se busca
     * si no aparece ninguno de los documentos.
     */
    public record Segmento(List<Documento> documentos, Documento respaldo) {
    }

    /**
     * Analiza las dos columnas. La del tipo de operacion va primero; un documento repetido en
     * ambas (lo habitual es copiar el BL en la columna del BK) se busca una sola vez.
     */
    public static List<Segmento> analizar(String principal, String secundaria) {
        List<Segmento> segmentos = new ArrayList<>();
        Set<String> vistos = new LinkedHashSet<>();
        for (String campo : new String[] {principal, secundaria}) {
            for (Segmento s : analizar(campo)) {
                List<Documento> nuevos = s.documentos().stream()
                        .filter(d -> vistos.add(d.referencia()))
                        .toList();
                if (!nuevos.isEmpty()) {
                    segmentos.add(new Segmento(nuevos, s.respaldo()));
                }
            }
        }
        return segmentos;
    }

    public static List<Segmento> analizar(String campo) {
        if (campo == null) {
            return List.of();
        }
        String texto = campo.trim().toUpperCase(Locale.ROOT);
        if (texto.isEmpty() || SIN_DATO.contains(texto)) {
            return List.of();
        }

        String[] fichas = SEPARADORES.split(texto);
        // Un campo de una sola ficha es un documento aunque no tenga digitos: asi se escribio.
        boolean fichaUnica = fichas.length == 1;

        List<Segmento> segmentos = new ArrayList<>();
        for (String ficha : fichas) {
            String limpia = BORDES.matcher(ficha).replaceAll("");
            if (limpia.isEmpty() || LINEA_BUDGET.matcher(limpia).matches()) {
                continue;
            }
            List<String> piezas = new ArrayList<>();
            for (String trozo : unir(limpia.split("/+"), "/")) {
                piezas.addAll(unir(trozo.split("-+"), "-"));
            }
            List<Documento> documentos = piezas.stream()
                    .filter(p -> esDocumento(p, fichaUnica))
                    .map(ReferenciasDocumento::documento)
                    .toList();
            boolean partido = piezas.size() > 1;
            Documento respaldo = partido && esDocumento(limpia, fichaUnica) ? documento(limpia) : null;

            if (!documentos.isEmpty()) {
                segmentos.add(new Segmento(documentos, respaldo));
            } else if (respaldo != null) {
                segmentos.add(new Segmento(List.of(respaldo), null));
            }
        }
        return segmentos;
    }

    /** Vuelve a pegar los trozos cortos a su vecino. */
    static List<String> unir(String[] trozos, String separador) {
        List<String> resultado = new ArrayList<>();
        String arrastre = "";
        for (String t : trozos) {
            if (t.isEmpty()) {
                continue;
            }
            String actual = arrastre.isEmpty() ? t : arrastre + separador + t;
            if (t.length() < MIN_PIEZA) {
                arrastre = actual;
            } else {
                resultado.add(actual);
                arrastre = "";
            }
        }
        if (!arrastre.isEmpty()) {
            if (resultado.isEmpty()) {
                resultado.add(arrastre);
            } else {
                int ultimo = resultado.size() - 1;
                resultado.set(ultimo, resultado.get(ultimo) + separador + arrastre);
            }
        }
        return resultado;
    }

    private static boolean esDocumento(String valor, boolean fichaUnica) {
        if (valor.length() < MIN_DOCUMENTO && !fichaUnica) {
            return false;
        }
        // Palabras sueltas ("SEGUN", "LISTA", "VARIOS") no son documentos.
        return fichaUnica || DIGITO.matcher(valor).find();
    }

    private static Documento documento(String referencia) {
        List<String> variantes = new ArrayList<>();
        variantes.add(referencia);
        var m = CON_PREFIJO.matcher(referencia);
        if (m.matches()) {
            variantes.add(m.group(1));
        }
        return new Documento(referencia, List.copyOf(variantes));
    }

    /** Integrales presentes en un texto, sin repetir y en orden. */
    public static List<String> integrales(String texto) {
        if (texto == null) {
            return List.of();
        }
        Map<String, Boolean> vistos = new LinkedHashMap<>();
        var m = INTEGRAL.matcher(texto.toUpperCase(Locale.ROOT));
        while (m.find()) {
            vistos.put(m.group(), Boolean.TRUE);
        }
        return new ArrayList<>(vistos.keySet());
    }

    /** Numero de documentos distintos que se buscarian para un anticipo. */
    public static int contarDocumentos(String principal, String secundaria) {
        return analizar(principal, secundaria).stream().mapToInt(s -> s.documentos().size()).sum();
    }
}
