package com.dpworld.paycontrol.graph;

/**
 * Audiencias de token necesarias. No son intercambiables entre si: un token emitido para
 * Graph no sirve contra la API REST clasica de SharePoint, que es la unica capaz de
 * adjuntar archivos a un elemento de lista.
 */
public enum TokenAudience {

    /** Microsoft Graph: alta, edicion y consulta de elementos de lista, y Excel. */
    GRAPH("MS_GRAPH_REFRESH_TOKEN"),

    /** API REST clasica de SharePoint: adjuntos y resolucion de usuarios (ensureuser). */
    SHAREPOINT("MS_SP_REFRESH_TOKEN"),

    /** Envio de correo. Se separa porque puede requerir otra aplicacion o consentimiento. */
    MAIL("MS_MAIL_REFRESH_TOKEN");

    private final String variableDeEntorno;

    TokenAudience(String variableDeEntorno) {
        this.variableDeEntorno = variableDeEntorno;
    }

    /**
     * Variable de {@code .env} desde la que se vuelve a sembrar esta credencial.
     *
     * <p>Va en el enum para que los mensajes de error puedan decir exactamente que linea hay que
     * rellenar. Citar la propiedad de {@code application.yml} obligaba a traducirla mentalmente a
     * la variable, y los nombres no se parecen: {@code sharepoint} contra {@code MS_SP_...}.
     */
    public String variableDeEntorno() {
        return variableDeEntorno;
    }
}
