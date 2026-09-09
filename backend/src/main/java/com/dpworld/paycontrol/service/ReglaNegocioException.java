package com.dpworld.paycontrol.service;

/**
 * Violacion de una regla de negocio atribuible a los datos enviados.
 * El controlador la traduce a 400 con un mensaje apto para mostrar al usuario.
 */
public class ReglaNegocioException extends RuntimeException {

    private final String campo;

    public ReglaNegocioException(String mensaje) {
        this(null, mensaje);
    }

    public ReglaNegocioException(String campo, String mensaje) {
        super(mensaje);
        this.campo = campo;
    }

    public String campo() {
        return campo;
    }
}
