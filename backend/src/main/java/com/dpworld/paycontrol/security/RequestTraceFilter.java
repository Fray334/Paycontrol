package com.dpworld.paycontrol.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.UUID;
import org.slf4j.MDC;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Asigna un identificador a cada peticion y publica en el MDC la IP y el user agent, para
 * que el log de aplicacion y la tabla de auditoria puedan correlacionarse.
 *
 * <p>El identificador se devuelve en {@code X-Request-Id}: cuando un usuario reporta un
 * fallo basta ese valor para reconstruir la traza completa.
 */
@Component
public class RequestTraceFilter extends OncePerRequestFilter {

    public static final String HEADER = "X-Request-Id";

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {

        String entrante = request.getHeader(HEADER);
        // No se confia en el valor del cliente mas alla de su uso como correlacion, y se
        // acota para que no pueda inflar el log.
        String requestId = StringUtils.hasText(entrante) && entrante.length() <= 64
                ? entrante.replaceAll("[^A-Za-z0-9\\-_]", "")
                : UUID.randomUUID().toString();

        String userAgent = request.getHeader("User-Agent");

        MDC.put("requestId", requestId);
        MDC.put("clientIp", ClientIp.of(request));
        if (StringUtils.hasText(userAgent)) {
            MDC.put("userAgent", userAgent.length() > 300 ? userAgent.substring(0, 300) : userAgent);
        }
        response.setHeader(HEADER, requestId);

        try {
            chain.doFilter(request, response);
        } finally {
            MDC.remove("requestId");
            MDC.remove("clientIp");
            MDC.remove("userAgent");
        }
    }
}
