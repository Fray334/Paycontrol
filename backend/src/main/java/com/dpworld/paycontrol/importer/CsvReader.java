package com.dpworld.paycontrol.importer;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Lector de CSV conforme a RFC 4180.
 *
 * <p>Se implementa a mano en lugar de anadir una dependencia porque los ficheros exportados
 * de SharePoint traen dos particularidades que un split por comas no resuelve: campos
 * entrecomillados con comas dentro (razones sociales) y saltos de linea embebidos dentro de
 * un campo (la columna Observaciones).
 */
public final class CsvReader {

    private CsvReader() {
    }

    /** Lee el fichero completo y devuelve cada fila indexada por el nombre de columna. */
    public static List<Map<String, String>> leer(Path ruta) throws IOException {
        try (InputStream in = Files.newInputStream(ruta)) {
            return leer(in);
        }
    }

    public static List<Map<String, String>> leer(InputStream in) throws IOException {
        // Los exports de SharePoint vienen en UTF-8 con BOM.
        BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));

        List<List<String>> filas = parsear(reader);
        if (filas.isEmpty()) {
            return List.of();
        }

        List<String> cabeceras = filas.get(0);
        if (!cabeceras.isEmpty()) {
            cabeceras.set(0, quitarBom(cabeceras.get(0)));
        }

        List<Map<String, String>> resultado = new ArrayList<>(filas.size() - 1);
        for (int i = 1; i < filas.size(); i++) {
            List<String> fila = filas.get(i);
            if (fila.size() == 1 && fila.get(0).isBlank()) {
                continue;
            }
            Map<String, String> mapa = new LinkedHashMap<>();
            for (int c = 0; c < cabeceras.size(); c++) {
                mapa.put(cabeceras.get(c), c < fila.size() ? fila.get(c) : "");
            }
            resultado.add(mapa);
        }
        return resultado;
    }

    private static List<List<String>> parsear(BufferedReader reader) throws IOException {
        List<List<String>> filas = new ArrayList<>();
        List<String> filaActual = new ArrayList<>();
        StringBuilder campo = new StringBuilder();
        boolean entreComillas = false;

        int leido;
        while ((leido = reader.read()) != -1) {
            char c = (char) leido;

            if (entreComillas) {
                if (c == '"') {
                    // Una comilla doble escapada representa una comilla literal.
                    reader.mark(1);
                    int siguiente = reader.read();
                    if (siguiente == '"') {
                        campo.append('"');
                    } else {
                        entreComillas = false;
                        if (siguiente != -1) {
                            reader.reset();
                        }
                    }
                } else {
                    campo.append(c);
                }
                continue;
            }

            switch (c) {
                case '"' -> entreComillas = true;
                case ',' -> {
                    filaActual.add(campo.toString());
                    campo.setLength(0);
                }
                case '\r' -> {
                    // Se ignora: el salto real lo marca el \n siguiente.
                }
                case '\n' -> {
                    filaActual.add(campo.toString());
                    campo.setLength(0);
                    filas.add(filaActual);
                    filaActual = new ArrayList<>();
                }
                default -> campo.append(c);
            }
        }

        if (campo.length() > 0 || !filaActual.isEmpty()) {
            filaActual.add(campo.toString());
            filas.add(filaActual);
        }
        return filas;
    }

    private static String quitarBom(String valor) {
        return valor != null && !valor.isEmpty() && valor.charAt(0) == '﻿' ? valor.substring(1) : valor;
    }

    /** Devuelve el valor recortado, o null si esta vacio. Normaliza el espacio duro (U+00A0). */
    public static String valor(Map<String, String> fila, String columna) {
        String bruto = fila.get(columna);
        if (bruto == null) {
            return null;
        }
        String limpio = bruto.replace(' ', ' ').trim();
        return limpio.isEmpty() ? null : limpio;
    }
}
