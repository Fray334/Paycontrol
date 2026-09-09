package com.dpworld.paycontrol.security;

import com.dpworld.paycontrol.config.PaycontrolProperties;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Map;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/** Aplica el limite de peticiones por IP antes de intentar autenticar. */
@Component
public class RateLimitFilter extends OncePerRequestFilter {

    private final RateLimiter limiter;
    private final PaycontrolProperties props;
    private final AuditService audit;

    public RateLimitFilter(RateLimiter limiter, PaycontrolProperties props, AuditService audit) {
        this.limiter = limiter;
        this.props = props;
        this.audit = audit;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI();
        return path.startsWith("/actuator/health");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {

        if (!props.rateLimit().enabled()) {
            chain.doFilter(request, response);
            return;
        }

        String ip = ClientIp.of(request);
        if (!limiter.permitir("ip:" + ip, props.rateLimit().requestsPerMinutePerIp())) {
            audit.registrar(null, ip, "RATE_LIMIT", request.getRequestURI(), "DENEGADO",
                    Map.of("limite", props.rateLimit().requestsPerMinutePerIp()));
            response.setStatus(429);
            response.setHeader("Retry-After", String.valueOf(limiter.esperaSugerida("ip:" + ip)));
            response.setContentType("application/json;charset=UTF-8");
            response.getWriter().write(
                    "{\"error\":\"demasiadas_peticiones\",\"mensaje\":\"Ha superado el limite de peticiones. Intente en unos segundos.\"}");
            return;
        }

        chain.doFilter(request, response);
    }
}
