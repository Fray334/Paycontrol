package com.dpworld.paycontrol.security;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.time.Duration;
import org.springframework.stereotype.Component;

/**
 * Limitador de peticiones por clave, con ventana deslizante aproximada (token bucket).
 *
 * <p>Es deliberadamente sencillo y en memoria: cubre la recomendacion del informe de
 * seguridad sobre "limites de envio por IP" sin introducir una dependencia externa. Con
 * varias instancias detras de un balanceador el limite pasa a ser por instancia; llegado
 * ese punto conviene moverlo al borde (Cloudflare) o a un contador compartido.
 */
@Component
public class RateLimiter {

    private final Cache<String, Bucket> buckets = Caffeine.newBuilder()
            .expireAfterAccess(Duration.ofMinutes(10))
            .maximumSize(100_000)
            .build();

    /**
     * @return true si la peticion cabe dentro del limite, false si debe rechazarse
     */
    public boolean permitir(String clave, int porMinuto) {
        if (porMinuto <= 0) {
            return true;
        }
        Bucket bucket = buckets.get(clave, k -> new Bucket(porMinuto));
        return bucket.intentar(porMinuto);
    }

    /** Segundos que conviene esperar antes de reintentar. */
    public long esperaSugerida(String clave) {
        Bucket bucket = buckets.getIfPresent(clave);
        return bucket == null ? 60 : bucket.segundosHastaRecarga();
    }

    private static final class Bucket {
        private double tokens;
        private long ultimaRecarga;

        Bucket(int capacidad) {
            this.tokens = capacidad;
            this.ultimaRecarga = System.nanoTime();
        }

        synchronized boolean intentar(int porMinuto) {
            recargar(porMinuto);
            if (tokens >= 1) {
                tokens -= 1;
                return true;
            }
            return false;
        }

        private void recargar(int porMinuto) {
            long ahora = System.nanoTime();
            double segundos = (ahora - ultimaRecarga) / 1_000_000_000.0;
            ultimaRecarga = ahora;
            tokens = Math.min(porMinuto, tokens + segundos * (porMinuto / 60.0));
        }

        synchronized long segundosHastaRecarga() {
            return tokens >= 1 ? 0 : 5;
        }
    }
}
