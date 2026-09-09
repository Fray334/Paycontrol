package com.dpworld.paycontrol.graph;

/**
 * Obtiene access tokens de Microsoft Entra.
 *
 * <p>Existen dos implementaciones seleccionables por {@code paycontrol.graph.credential-mode}:
 * <ul>
 *   <li>{@code REFRESH_TOKEN}: canjea un refresh token de usuario. Permite arrancar sin
 *       depender de que TI registre una aplicacion, pero el token caduca y las acciones
 *       quedan atribuidas a esa persona.</li>
 *   <li>{@code CLIENT_CREDENTIALS}: la aplicacion se autentica como si misma. Es la opcion
 *       correcta para un servicio permanente.</li>
 * </ul>
 * El resto del backend no distingue cual esta activa.
 */
public interface MicrosoftTokenProvider {

    /**
     * @return un access token vigente para la audiencia indicada
     * @throws GraphException si no se puede obtener
     */
    String token(TokenAudience audience);

    /** Descarta el token cacheado, para forzar renovacion tras un 401. */
    void invalidate(TokenAudience audience);

    String mode();
}
