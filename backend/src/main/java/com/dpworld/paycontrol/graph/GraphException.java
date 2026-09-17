package com.dpworld.paycontrol.graph;

/** Fallo al hablar con Microsoft Graph, SharePoint o Entra. */
public class GraphException extends RuntimeException {

    private final int statusCode;

    public GraphException(String message) {
        this(message, 0, null);
    }

    public GraphException(String message, Throwable cause) {
        this(message, 0, cause);
    }

    public GraphException(String message, int statusCode, Throwable cause) {
        super(message, cause);
        this.statusCode = statusCode;
    }

    public int statusCode() {
        return statusCode;
    }

    public boolean esAutenticacion() {
        return statusCode == 401 || statusCode == 403;
    }

    /** Errores transitorios que justifican reintentar con espera creciente. */
    public boolean esReintentable() {
        return statusCode == 429 || statusCode == 503 || statusCode == 504 || statusCode == 0;
    }

    /**
     * El elemento ya no esta en la lista.
     *
     * <p>No basta con mirar el codigo: la REST clasica de SharePoint responde <b>400</b> con una
     * {@code System.ArgumentException} —no 404— cuando alguien borro el elemento. Se comprueba
     * tambien el HRESULT {@code -2147024809}, que es estable, porque el texto viene en el idioma
     * del inquilino y dejar la deteccion colgando de una frase en ingles seria fragil.
     */
    public boolean esElementoInexistente() {
        if (statusCode == 404) {
            return true;
        }
        String mensaje = getMessage() == null ? "" : getMessage();
        return statusCode == 400
               && (mensaje.contains("-2147024809") || mensaje.contains("does not exist"));
    }
}
