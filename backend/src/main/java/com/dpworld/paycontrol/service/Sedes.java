package com.dpworld.paycontrol.service;

import java.util.List;

/**
 * Sedes admitidas en la columna de eleccion "Sede" de la lista de anticipos (añadida el
 * 2026-09-14).
 *
 * <p>Es la unica copia de la lista: la validacion del alta la usa y el formulario la pide a
 * {@code /api/v1/catalogos/opciones}. Si se agrega una opcion en SharePoint hay que agregarla
 * aqui; al reves no, porque SharePoint rechazaria un valor que no esta entre sus opciones.
 */
public final class Sedes {

    public static final List<String> OPCIONES = List.of("CLL", "PAI");

    private Sedes() {
    }
}
