package com.dpworld.paycontrol.security;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.util.StringUtils;

/**
 * Resuelve la IP real del cliente. Detras de un reverse proxy o de Cloudflare, la IP del socket
 * es la del proxy; se prioriza la cabecera que inyecta el borde.
 *
 * <p>Importante: estas cabeceras solo son de fiar si el proxy las sobreescribe. El reverse proxy
 * debe estar configurado para descartar las que llegan del exterior.
 */
public final class ClientIp {

    private ClientIp() {
    }

    public static String of(HttpServletRequest request) {
        String cf = request.getHeader("CF-Connecting-IP");
        if (StringUtils.hasText(cf)) {
            return cf.trim();
        }
        String forwarded = request.getHeader("X-Forwarded-For");
        if (StringUtils.hasText(forwarded)) {
            int comma = forwarded.indexOf(',');
            return (comma > 0 ? forwarded.substring(0, comma) : forwarded).trim();
        }
        String remote = request.getRemoteAddr();
        return remote == null ? "desconocida" : remote;
    }
}
