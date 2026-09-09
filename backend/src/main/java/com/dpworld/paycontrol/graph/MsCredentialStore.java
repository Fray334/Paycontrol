package com.dpworld.paycontrol.graph;

import com.dpworld.paycontrol.config.PaycontrolProperties;
import com.dpworld.paycontrol.domain.MsCredential;
import com.dpworld.paycontrol.repo.MsCredentialRepository;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Custodia de las credenciales de Microsoft en base de datos.
 *
 * <p>Vive en un bean aparte a proposito: los metodos transaccionales invocados desde dentro
 * de la misma clase no pasan por el proxy de Spring y la transaccion no se abriria. Al
 * separarlo, la rotacion del refresh token queda realmente confirmada en su propia
 * transaccion, incluso si la operacion que la desencadeno acaba fallando.
 */
@Service
public class MsCredentialStore {

    private static final Logger log = LoggerFactory.getLogger(MsCredentialStore.class);

    private final MsCredentialRepository repository;
    private final PaycontrolProperties props;

    public MsCredentialStore(MsCredentialRepository repository, PaycontrolProperties props) {
        this.repository = repository;
        this.props = props;
    }

    /**
     * Devuelve la credencial de la audiencia, adoptando el refresh token de la configuracion
     * cuando es uno nuevo.
     *
     * <h2>El reparto de responsabilidades</h2>
     *
     * Los refresh tokens de Microsoft rotan: cada renovacion devuelve uno nuevo e invalida el
     * anterior. Asi que el valor bueno vive en la base de datos, no en {@code .env}. Pero cuando
     * uno caduca —o Entra ID revoca la familia entera al detectar que dos procesos reutilizan el
     * mismo— hace falta inyectar uno desde fuera. Las variables de entorno son esa via.
     *
     * <p>Las dos reglas ingenuas fallan cada una por su lado:
     * <ul>
     *   <li><b>Sembrar solo si la fila no existe</b> (como estaba): editar {@code .env} y
     *       reiniciar no hacia absolutamente nada, porque la fila existia desde el primer dia.
     *       Y sin error ni aviso: la aplicacion seguia reintentando con el token revocado.</li>
     *   <li><b>Adoptar siempre lo configurado</b>: en el siguiente arranque pisaria el token ya
     *       rotado —el unico valido— con el del archivo, que a esas alturas esta caducado.</li>
     * </ul>
     *
     * <p>La regla que si funciona compara contra la huella de lo ultimo que se adopto: se toma el
     * valor configurado cuando <em>no es el mismo que ya se tomo</em>, es decir, cuando una
     * persona ha puesto algo nuevo en el archivo a proposito. Mientras no cambie, manda la base
     * de datos y la rotacion automatica sigue su curso sin interferencias.
     */
    @Transactional
    public MsCredential cargarOSembrar(TokenAudience audience) {
        Optional<MsCredential> existente = repository.findById(audience.name());

        // Una configuracion ausente no es motivo para fallar si ya hay credencial guardada:
        // pasado el primer arranque, el archivo deja de ser necesario para operar.
        PaycontrolProperties.Graph.RefreshTokenCredential cfg;
        try {
            cfg = configuracionDe(audience);
        } catch (GraphException e) {
            if (existente.isPresent()) {
                return existente.get();
            }
            throw e;
        }
        String configurado = normalizar(cfg.refreshToken());

        if (existente.isEmpty()) {
            if (configurado == null) {
                throw new GraphException("Falta el refresh token de " + audience
                        + ". Rellene " + audience.variableDeEntorno() + " en .env y reinicie.");
            }
            MsCredential nueva = new MsCredential();
            nueva.setAudiencia(audience.name());
            nueva.setClientId(cfg.clientId());
            nueva.setScope(cfg.scope());
            nueva.setRefreshToken(configurado);
            nueva.setSemillaHash(huella(configurado));
            log.info("Credencial de {} sembrada desde configuracion", audience);
            return repository.save(nueva);
        }

        MsCredential guardada = existente.get();
        if (configurado == null || huella(configurado).equals(guardada.getSemillaHash())) {
            // Nada nuevo en el archivo: el token que manda es el que la rotacion dejo guardado.
            return guardada;
        }

        guardada.setClientId(cfg.clientId());
        guardada.setScope(cfg.scope());
        guardada.setRefreshToken(configurado);
        guardada.setSemillaHash(huella(configurado));
        guardada.setActualizadoEn(Instant.now());
        guardada.setUltimoError(null);
        guardada.setUltimoErrorEn(null);
        log.warn("Credencial de {} adoptada desde configuracion: se detecto un refresh token "
                 + "nuevo en el entorno. A partir de la siguiente renovacion manda el rotado, "
                 + "y esta variable se ignora hasta que vuelva a cambiar.", audience);
        return repository.save(guardada);
    }

    /**
     * Descarta los placeholders del archivo de ejemplo.
     *
     * <p>Sin esto, un {@code .env} recien copiado se tomaria como un token nuevo en cada arranque
     * y sobrescribiria el que rota correctamente. El fallo se veria mucho despues del despliegue
     * que lo causo.
     */
    private static String normalizar(String valor) {
        if (valor == null || valor.isBlank() || valor.startsWith("PEGUE_AQUI")) {
            return null;
        }
        return valor.trim();
    }

    private static String huella(String valor) {
        try {
            byte[] resumen = MessageDigest.getInstance("SHA-256")
                    .digest(valor.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(resumen);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 deberia estar siempre disponible", e);
        }
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void rotar(TokenAudience audience, String nuevoRefreshToken) {
        repository.findById(audience.name()).ifPresent(c -> {
            c.setRefreshToken(nuevoRefreshToken);
            c.setActualizadoEn(Instant.now());
            c.setUltimoError(null);
            c.setUltimoErrorEn(null);
            repository.save(c);
        });
        log.info("Refresh token rotado y persistido para la audiencia {}", audience);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void registrarError(TokenAudience audience, String mensaje) {
        repository.findById(audience.name()).ifPresent(c -> {
            String texto = mensaje == null ? "error desconocido" : mensaje;
            c.setUltimoError(texto.substring(0, Math.min(500, texto.length())));
            c.setUltimoErrorEn(Instant.now());
            repository.save(c);
        });
    }

    private PaycontrolProperties.Graph.RefreshTokenCredential configuracionDe(TokenAudience audience) {
        Map<String, PaycontrolProperties.Graph.RefreshTokenCredential> configurados =
                props.graph().refreshTokens();
        if (configurados == null || configurados.isEmpty()) {
            throw new GraphException("paycontrol.graph.refresh-tokens no esta configurado");
        }
        PaycontrolProperties.Graph.RefreshTokenCredential cfg =
                configurados.get(audience.name().toLowerCase(Locale.ROOT));
        if (cfg == null) {
            cfg = configurados.get(audience.name());
        }
        if (cfg == null) {
            throw new GraphException("Falta la credencial configurada para la audiencia " + audience);
        }
        return cfg;
    }
}
