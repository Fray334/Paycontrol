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
}
