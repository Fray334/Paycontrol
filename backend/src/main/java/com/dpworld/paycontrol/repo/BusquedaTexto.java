package com.dpworld.paycontrol.repo;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Convierte lo que alguien escribe en un buscador en condiciones LIKE.
 *
 * <p>Cada palabra se busca por separado y tienen que aparecer todas, en cualquier orden y en
 * cualquier campo: "5012 maersk" encuentra el anticipo VB5012-08-26 de MAERSK. Sin distinguir
 * mayusculas ni tildes. Los comodines de LIKE que escriba la persona se escapan: un "%" buscado
 * es un "%", no "cualquier cosa".
 */
public final class BusquedaTexto {

    /** Mismas letras que el translate() de la columna texto_busqueda (V14). */
    public static final String CON_TILDE = "áéíóúüñàèìòùâêîôû";
    public static final String SIN_TILDE = "aeiouunaeiouaeiou";

    private static final int MAX_TERMINOS = 8;

    private BusquedaTexto() {
    }

    public static String normalizar(String texto) {
        StringBuilder sb = new StringBuilder(texto.toLowerCase(Locale.ROOT));
        for (int i = 0; i < sb.length(); i++) {
            int j = CON_TILDE.indexOf(sb.charAt(i));
            if (j >= 0) {
                sb.setCharAt(i, SIN_TILDE.charAt(j));
            }
        }
        return sb.toString();
    }

    /** Palabras distintas, normalizadas y con los comodines escapados. Como mucho ocho. */
    public static List<String> terminos(String texto) {
        if (texto == null || texto.isBlank()) {
            return List.of();
        }
        Set<String> terminos = new LinkedHashSet<>();
        for (String t : normalizar(texto.trim()).split("\\s+")) {
            if (!t.isEmpty()) {
                terminos.add(t.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_"));
            }
            if (terminos.size() == MAX_TERMINOS) {
                break;
            }
        }
        return new ArrayList<>(terminos);
    }

    /**
     * Condicion SQL (empieza por " AND") para que cada termino aparezca en alguna de las
     * expresiones. Las expresiones deben estar ya en minusculas y sin tildes, o envolverse con
     * {@link #sinTildes(String)}. Los valores se anaden a {@code params}.
     */
    public static String condicion(String texto, List<String> expresiones, Map<String, Object> params) {
        StringBuilder sb = new StringBuilder();
        List<String> terminos = terminos(texto);
        for (int i = 0; i < terminos.size(); i++) {
            String nombre = "busqueda" + i;
            params.put(nombre, "%" + terminos.get(i) + "%");
            sb.append(" AND (");
            for (int c = 0; c < expresiones.size(); c++) {
                if (c > 0) {
                    sb.append(" OR ");
                }
                sb.append(expresiones.get(c)).append(" LIKE :").append(nombre).append(" ESCAPE '\\'");
            }
            sb.append(')');
        }
        return sb.toString();
    }

    /** Envuelve una columna para compararla en minusculas y sin tildes. */
    public static String sinTildes(String columna) {
        return "translate(lower(COALESCE(" + columna + ", '')), '" + CON_TILDE + "', '" + SIN_TILDE + "')";
    }
}
