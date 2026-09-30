package com.dpworld.paycontrol.security;

/**
 * Abstraccion del proveedor de identidad. Existen dos implementaciones intercambiables por
 * configuracion ({@code paycontrol.auth.provider}): Firebase Authentication y Entra ID.
 * Ningun otro punto del backend conoce cual esta activa.
 */
public interface TokenVerifier {

    /**
     * @param rawToken el ID token / access token recibido en la cabecera Authorization
     * @return la identidad verificada
     * @throws InvalidTokenException si la firma, el emisor, la audiencia o la vigencia fallan
     */
    VerifiedIdentity verify(String rawToken) throws InvalidTokenException;

    String providerName();

    /**
     * Datos crudos extraidos del token, antes de aplicar reglas de autorizacion locales.
     *
     * @param authTime segundos UNIX del inicio de sesion ({@code auth_time}). No cambia al renovar
     *                 el token cada hora, asi que identifica la sesion; nulo si el proveedor no lo da.
     */
    record VerifiedIdentity(
            String subject,
            String email,
            String displayName,
            boolean emailVerified,
            boolean mfaSatisfied,
            Long authTime) {
    }

    class InvalidTokenException extends Exception {
        public InvalidTokenException(String message) {
            super(message);
        }

        public InvalidTokenException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
