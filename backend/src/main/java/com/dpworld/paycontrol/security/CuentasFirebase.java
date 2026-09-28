package com.dpworld.paycontrol.security;

import com.dpworld.paycontrol.config.PaycontrolProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.google.auth.oauth2.GoogleCredentials;
import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.auth.FirebaseAuthException;
import com.google.firebase.auth.UserRecord;
import java.io.IOException;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * Cuentas de Firebase Authentication vistas desde el servidor: crearlas, darles el enlace para
 * definir la contrasena y quitarles el segundo factor.
 *
 * <p>Lo del segundo factor va por la API REST de Identity Toolkit porque el SDK de Java no lo
 * ofrece (el de Node si). Usa las mismas credenciales de cuenta de servicio que el SDK.
 */
@Component
@ConditionalOnProperty(name = "paycontrol.auth.provider", havingValue = "firebase", matchIfMissing = true)
public class CuentasFirebase {

    private static final Logger log = LoggerFactory.getLogger(CuentasFirebase.class);
    private static final String BASE = "https://identitytoolkit.googleapis.com/v1/projects/";
    private static final SecureRandom AZAR = new SecureRandom();

    /**
     * Si la contrasena cambio hasta este margen despues de crear la cuenta, la puso el servidor
     * al crearla y el usuario todavia no ha definido la suya.
     */
    private static final long MARGEN_CONTRASENA_INICIAL_MS = 120_000;

    private final FirebaseTokenVerifier verificador;
    private final PaycontrolProperties.Auth.Firebase cfg;
    private final RestClient http;
    private GoogleCredentials credenciales;

    public CuentasFirebase(FirebaseTokenVerifier verificador, PaycontrolProperties props, RestClient.Builder builder) {
        this.verificador = verificador;
        this.cfg = props.auth().firebase();
        this.http = builder.clone().build();
    }

    /** Estado de una cuenta, sin nada secreto. */
    public record Cuenta(String uid, String email, boolean verificada, boolean deshabilitada,
                         boolean conSegundoFactor, boolean contrasenaDefinida, Instant creada,
                         Instant ultimoAcceso) {
    }

    /** Lo necesario para el correo: el codigo del enlace y si la cuenta se acaba de crear. */
    public record Enlace(String codigo, boolean cuentaNueva) {
    }

    public boolean operativo() {
        return verificador.auth() != null;
    }

    public Optional<Cuenta> buscar(String email) {
        JsonNode r = post("accounts:lookup", Map.of("email", List.of(normalizar(email))));
        JsonNode users = r == null ? null : r.get("users");
        if (users == null || !users.isArray() || users.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(aCuenta(users.get(0)));
    }

    /** Todas las cuentas del proyecto. Son decenas: se leen de mil en mil. */
    public List<Cuenta> listar() {
        List<Cuenta> cuentas = new ArrayList<>();
        String pagina = null;
        do {
            UriComponentsBuilder uri = UriComponentsBuilder.fromUriString(BASE + cfg.projectId() + "/accounts:batchGet")
                    .queryParam("maxResults", 1000);
            if (pagina != null) {
                uri.queryParam("nextPageToken", pagina);
            }
            JsonNode r = http.get().uri(uri.build().toUri())
                    .header("Authorization", "Bearer " + token())
                    .retrieve().body(JsonNode.class);
            if (r != null && r.has("users")) {
                r.get("users").forEach(u -> cuentas.add(aCuenta(u)));
            }
            pagina = r != null && r.hasNonNull("nextPageToken") && !r.get("nextPageToken").asText().isBlank()
                    ? r.get("nextPageToken").asText() : null;
        } while (pagina != null);
        return cuentas;
    }

    /**
     * Deja la cuenta lista para que su dueno defina la contrasena y devuelve el codigo del enlace.
     *
     * <p>Se crea con el correo verificado y una contrasena al azar que nadie conoce: la unica forma
     * de entrar es el enlace enviado a ese buzon, asi que la verificacion la da el propio enlace.
     * Firebase exige correo verificado para inscribir el segundo factor.
     *
     * <p>Una cuenta que ya existia sin verificar y sin segundo factor la creo alguien por fuera:
     * se le cambia la contrasena y se cierran sus sesiones, para que no se adelante al dueno.
     */
    public Enlace prepararEnlace(String email) throws FirebaseAuthException {
        FirebaseAuth auth = exigir();
        String correo = normalizar(email);
        Optional<Cuenta> existente = buscar(correo);
        boolean nueva = existente.isEmpty();
        if (nueva) {
            auth.createUser(new UserRecord.CreateRequest()
                    .setEmail(correo)
                    .setEmailVerified(true)
                    .setPassword(contrasenaAlAzar()));
            log.info("Cuenta creada para {}", correo);
        } else if (!existente.get().verificada() && !existente.get().conSegundoFactor()) {
            auth.updateUser(new UserRecord.UpdateRequest(existente.get().uid())
                    .setEmailVerified(true)
                    .setPassword(contrasenaAlAzar()));
            auth.revokeRefreshTokens(existente.get().uid());
            log.warn("Cuenta de {} sin verificar y sin segundo factor: contrasena invalidada antes del enlace", correo);
        }
        String enlace = auth.generatePasswordResetLink(correo);
        String codigo = UriComponentsBuilder.fromUriString(enlace).build().getQueryParams().getFirst("oobCode");
        if (codigo == null || codigo.isBlank()) {
            throw new IllegalStateException("Firebase devolvio un enlace sin codigo");
        }
        return new Enlace(codigo, nueva);
    }

    /** Quita todos los segundos factores y cierra las sesiones: al entrar se pedira inscribir uno. */
    public boolean quitarSegundoFactor(String email) throws FirebaseAuthException {
        Optional<Cuenta> cuenta = buscar(email);
        if (cuenta.isEmpty()) {
            return false;
        }
        // Un objeto mfa vacio borra las inscripciones; es lo que envia el SDK de Node con
        // enrolledFactors: null.
        post("accounts:update", Map.of("localId", cuenta.get().uid(), "mfa", Map.of()));
        exigir().revokeRefreshTokens(cuenta.get().uid());
        return true;
    }

    public void cerrarSesiones(String email) {
        try {
            Optional<Cuenta> cuenta = buscar(email);
            if (cuenta.isPresent()) {
                exigir().revokeRefreshTokens(cuenta.get().uid());
            }
        } catch (Exception e) {
            // La lista ya lo rechaza en cada peticion; cerrar sesiones solo lo adelanta.
            log.warn("No se pudieron cerrar las sesiones de {}: {}", email, e.getMessage());
        }
    }

    private FirebaseAuth exigir() {
        FirebaseAuth auth = verificador.auth();
        if (auth == null) {
            throw new IllegalStateException("Firebase Admin no esta configurado en este entorno");
        }
        return auth;
    }

    private JsonNode post(String metodo, Object cuerpo) {
        return http.post().uri(BASE + cfg.projectId() + "/" + metodo)
                .header("Authorization", "Bearer " + token())
                .contentType(MediaType.APPLICATION_JSON)
                .body(cuerpo)
                .retrieve()
                .body(JsonNode.class);
    }

    private synchronized String token() {
        try {
            if (credenciales == null) {
                credenciales = FirebaseTokenVerifier.credenciales(cfg)
                        .createScoped(List.of("https://www.googleapis.com/auth/cloud-platform"));
            }
            credenciales.refreshIfExpired();
            return credenciales.getAccessToken().getTokenValue();
        } catch (IOException e) {
            throw new IllegalStateException("No se pudo obtener el token de la cuenta de servicio", e);
        }
    }

    private static Cuenta aCuenta(JsonNode u) {
        Instant creada = milis(u, "createdAt");
        Instant contrasena = milis(u, "passwordUpdatedAt");
        boolean definida = contrasena != null && creada != null
                && contrasena.toEpochMilli() - creada.toEpochMilli() > MARGEN_CONTRASENA_INICIAL_MS;
        JsonNode mfa = u.get("mfaInfo");
        return new Cuenta(
                u.path("localId").asText(),
                u.path("email").asText("").toLowerCase(Locale.ROOT),
                u.path("emailVerified").asBoolean(false),
                u.path("disabled").asBoolean(false),
                mfa != null && mfa.isArray() && !mfa.isEmpty(),
                definida,
                creada,
                milis(u, "lastLoginAt"));
    }

    /** Identity Toolkit da los instantes como milisegundos, a veces en texto y a veces en numero. */
    private static Instant milis(JsonNode u, String campo) {
        JsonNode v = u.get(campo);
        if (v == null || v.isNull()) {
            return null;
        }
        try {
            return Instant.ofEpochMilli(v.isNumber() ? v.asLong() : Long.parseLong(v.asText()));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String contrasenaAlAzar() {
        byte[] b = new byte[32];
        AZAR.nextBytes(b);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }

    private static String normalizar(String email) {
        return email == null ? "" : email.trim().toLowerCase(Locale.ROOT);
    }
}
