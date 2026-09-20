package com.dpworld.paycontrol.service;

import com.dpworld.paycontrol.config.PaycontrolProperties;
import com.dpworld.paycontrol.graph.GraphException;
import com.dpworld.paycontrol.graph.SharePointListClient;
import com.dpworld.paycontrol.graph.SharePointRestClient;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Deja Historico_Anticipos lista para recibir la migracion (spec, secciones 6 y 7.3).
 *
 * <p>Dos cosas, las dos idempotentes: las columnas de trazabilidad y el limite de versiones. La
 * migracion las asegura antes de cada lote que escribe, asi que si alguien borra una columna o
 * baja el limite a mano, se corrige en vez de dejar elementos sin su ID de origen o con el
 * historial recortado.
 *
 * <p>Cada dato de auditoria va en una columna del mismo tipo que en el origen (fecha, persona), no
 * como texto: asi se puede filtrar, ordenar y agrupar igual que el campo original.
 */
@Service
public class PreparacionHistorico {

    private static final Logger log = LoggerFactory.getLogger(PreparacionHistorico.class);

    /**
     * Versiones que guarda el historico. El de fabrica (50) recortaria el historial: hay rendidos
     * con 120 versiones (banco tecnico, 18/09/2026).
     */
    public static final int LIMITE_VERSIONES = 500;

    /** Nombre interno y definicion de Graph (columnDefinition) de cada columna. */
    record Columna(String nombre, Map<String, Object> definicion) {
    }

    static final List<Columna> COLUMNAS = List.of(
            new Columna("ID_Origen", Map.of(
                    "name", "ID_Origen",
                    "displayName", "ID_Origen",
                    "description", "ID del elemento en la lista de trabajo. Valores únicos: impide migrarlo dos veces.",
                    "number", Map.of("decimalPlaces", "none"),
                    "indexed", true,
                    "enforceUniqueValues", true)),
            fecha("Creado_Origen", "Fecha de creación en la lista de trabajo."),
            fecha("Modificado_Origen", "Última modificación en la lista de trabajo."),
            persona("Creado_por_Origen", "Quién lo creó en la lista de trabajo."),
            persona("Modificado_por_Origen", "Quién lo modificó por última vez en la lista de trabajo."),
            fecha("Migrado_en", "Cuándo se completó la copia al histórico."),
            new Columna("Lote_Migracion", Map.of(
                    "name", "Lote_Migracion",
                    "displayName", "Lote_Migracion",
                    "description", "Lote de migración que lo copió.",
                    "text", Map.of())));

    private final SharePointListClient listas;
    private final SharePointRestClient rest;
    private final PaycontrolProperties props;

    public PreparacionHistorico(SharePointListClient listas, SharePointRestClient rest, PaycontrolProperties props) {
        this.listas = listas;
        this.rest = rest;
        this.props = props;
    }

    public record Resultado(List<String> creadas, List<String> existentes, List<String> errores) {
    }

    /** Como esta la lista ahora mismo. Solo lectura. */
    public record Estado(List<String> columnasFaltantes, int limiteVersiones, boolean versionado) {

        public boolean lista() {
            return columnasFaltantes.isEmpty() && versionado && limiteVersiones >= LIMITE_VERSIONES;
        }
    }

    public Estado estado() {
        String listId = listaHistorico();
        Set<String> actuales = nombresDeColumnas(listId);
        List<String> faltan = COLUMNAS.stream().map(Columna::nombre).filter(n -> !actuales.contains(n)).toList();
        JsonNode p = rest.propiedadesLista(listId, "MajorVersionLimit,EnableVersioning");
        return new Estado(faltan, p.path("MajorVersionLimit").asInt(0), p.path("EnableVersioning").asBoolean(false));
    }

    public Resultado asegurarColumnas() {
        String listId = listaHistorico();
        Set<String> actuales = nombresDeColumnas(listId);

        List<String> creadas = new ArrayList<>();
        List<String> existentes = new ArrayList<>();
        List<String> errores = new ArrayList<>();
        for (Columna c : COLUMNAS) {
            if (actuales.contains(c.nombre())) {
                existentes.add(c.nombre());
                continue;
            }
            try {
                listas.crearColumna(listId, c.definicion());
                creadas.add(c.nombre());
            } catch (GraphException e) {
                errores.add(c.nombre() + ": " + e.getMessage());
            }
        }
        log.info("Columnas de Historico_Anticipos: creadas={} existentes={} errores={}", creadas, existentes, errores);
        return new Resultado(creadas, existentes, errores);
    }

    /** Sube el limite de versiones si esta por debajo de {@link #LIMITE_VERSIONES}. Devuelve el que queda. */
    public int asegurarLimiteVersiones() {
        String listId = listaHistorico();
        int actual = rest.propiedadesLista(listId, "MajorVersionLimit").path("MajorVersionLimit").asInt(0);
        if (actual >= LIMITE_VERSIONES) {
            return actual;
        }
        rest.actualizarLista(listId, Map.of("MajorVersionLimit", LIMITE_VERSIONES));
        int nuevo = rest.propiedadesLista(listId, "MajorVersionLimit").path("MajorVersionLimit").asInt(0);
        log.info("Limite de versiones de Historico_Anticipos: {} -> {}", actual, nuevo);
        return nuevo;
    }

    /**
     * Las columnas de eleccion del historico admiten lo mismo que las del origen.
     *
     * <p>La lista de trabajo acepta valores escritos a mano ("Permitir rellenar"): la Power App dejo
     * en «Tipo de operacion» valores como «Marítimo», «Aéreo» o «No aplica» que no estan entre las
     * opciones. El historico se creo sin esa marca y los rechazaria (simulacion del 19/09/2026: 71
     * anticipos). Se copia la marca y se anaden las opciones que falten; nunca se quita nada.
     *
     * @return columnas cambiadas, con lo que se hizo
     */
    public List<String> asegurarElecciones() {
        String historico = listaHistorico();
        Map<String, SharePointListClient.Eleccion> origen = listas.eleccionesDe(props.graph().lists().anticipos());
        Map<String, SharePointListClient.Eleccion> destino = listas.eleccionesDe(historico);
        List<String> cambios = new ArrayList<>();
        for (Map.Entry<String, SharePointListClient.Eleccion> e : origen.entrySet()) {
            SharePointListClient.Eleccion o = e.getValue();
            SharePointListClient.Eleccion d = destino.get(e.getKey());
            if (d == null) {
                continue;
            }
            java.util.LinkedHashSet<String> opciones = new java.util.LinkedHashSet<>(d.opciones());
            opciones.addAll(o.opciones());
            boolean textoLibre = d.textoLibre() || o.textoLibre();
            if (opciones.size() == d.opciones().size() && textoLibre == d.textoLibre()) {
                continue;
            }
            Map<String, Object> eleccion = new java.util.LinkedHashMap<>();
            eleccion.put("allowTextEntry", textoLibre);
            eleccion.put("choices", new ArrayList<>(opciones));
            if (d.mostrarComo() != null) {
                eleccion.put("displayAs", d.mostrarComo());
            }
            listas.actualizarColumna(historico, d.columnaId(), Map.of("choice", eleccion));
            cambios.add(e.getKey() + " (valores propios: " + d.textoLibre() + " → " + textoLibre
                    + ", opciones: " + d.opciones().size() + " → " + opciones.size() + ")");
        }
        if (!cambios.isEmpty()) {
            log.info("Columnas de eleccion de Historico_Anticipos igualadas al origen: {}", cambios);
        }
        return cambios;
    }

    private Set<String> nombresDeColumnas(String listId) {
        return listas.columnasDe(listId).stream()
                .map(SharePointListClient.ColumnaInfo::nombreInterno)
                .collect(Collectors.toSet());
    }

    private String listaHistorico() {
        String listId = props.graph().lists().historico();
        if (listId == null || listId.isBlank()) {
            throw new ReglaNegocioException("Falta SP_LIST_HISTORICO: no se sabe cuál es la lista histórica");
        }
        return listId;
    }

    private static Columna fecha(String nombre, String descripcion) {
        return new Columna(nombre, Map.of(
                "name", nombre,
                "displayName", nombre,
                "description", descripcion,
                "dateTime", Map.of("format", "dateTime", "displayAs", "standard")));
    }

    private static Columna persona(String nombre, String descripcion) {
        return new Columna(nombre, Map.of(
                "name", nombre,
                "displayName", nombre,
                "description", descripcion,
                "personOrGroup", Map.of("allowMultipleSelection", false, "chooseFromType", "peopleOnly")));
    }
}
