package com.dpworld.paycontrol.security;

import com.dpworld.paycontrol.config.PaycontrolProperties;
import com.google.auth.oauth2.GoogleCredentials;
import com.google.firebase.FirebaseApp;
import com.google.firebase.FirebaseOptions;
import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.auth.FirebaseAuthException;
import com.google.firebase.auth.FirebaseToken;
import java.io.ByteArrayInputStream;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * Verifica ID tokens emitidos por Firebase Authentication.
 *
 * <p>La verificacion es criptografica y offline: el SDK descarga y cachea las claves publicas
 * de Google. Se exige ademas que el token no haya sido revocado, lo que obliga a una consulta
 * al servicio de identidad y permite invalidar sesiones al instante.
 */
@Component
@ConditionalOnProperty(name = "paycontrol.auth.provider", havingValue = "firebase", matchIfMissing = true)
public class FirebaseTokenVerifier implements TokenVerifier {

    private static final Logger log = LoggerFactory.getLogger(FirebaseTokenVerifier.class);
    private static final String APP_NAME = "paycontrol";

    /** Nulo cuando no hay credenciales validas: en ese caso se rechaza todo intento de acceso. */
    private final FirebaseAuth firebaseAuth;

    public FirebaseTokenVerifier(PaycontrolProperties props) {
        PaycontrolProperties.Auth.Firebase cfg = Objects.requireNonNull(
                props.auth().firebase(), "paycontrol.auth.firebase no esta configurado");

        FirebaseAuth auth = null;
        try {
            FirebaseApp app = FirebaseApp.getApps().stream()
                    .filter(a -> APP_NAME.equals(a.getName()))
                    .findFirst()
                    .orElseGet(() -> {
                        try {
                            return FirebaseApp.initializeApp(buildOptions(cfg), APP_NAME);
                        } catch (IOException e) {
                            throw new IllegalStateException(e);
                        }
                    });
            auth = FirebaseAuth.getInstance(app);
            log.info("Firebase Admin inicializado para el proyecto {}", cfg.projectId());
        } catch (Exception e) {
            // Sin credenciales el arranque continua, pero DENEGANDO todo acceso. Se prefiere
            // esto a abortar el arranque porque hay tareas legitimas que no necesitan
            // autenticacion de usuario: aplicar migraciones o ejecutar la importacion inicial.
            // El modo degradado es seguro por construccion: falla cerrado, no abierto.
            log.error("""
                    ================================================================
                    Firebase Admin NO se pudo inicializar: {}
                    La aplicacion arranca en modo degradado y RECHAZARA todo intento
                    de autenticacion. Configure FIREBASE_PROJECT_ID y
                    FIREBASE_CREDENTIALS_PATH (ver docs/firebase-setup.md).
                    ================================================================""",
                    e.getMessage());
        }
        this.firebaseAuth = auth;
    }

    /** Indica si el verificador esta operativo. Lo consulta el indicador de salud. */
    public boolean operativo() {
        return firebaseAuth != null;
    }

    private static FirebaseOptions buildOptions(PaycontrolProperties.Auth.Firebase cfg) throws IOException {
        FirebaseOptions.Builder builder = FirebaseOptions.builder().setCredentials(credenciales(cfg));
        if (StringUtils.hasText(cfg.projectId())) {
            builder.setProjectId(cfg.projectId());
        }
        return builder.build();
    }

    /**
     * Credenciales de la cuenta de servicio. Tambien las usa {@link CuentasFirebase} para las
     * operaciones que el SDK de Java no ofrece (el segundo factor).
     */
    static GoogleCredentials credenciales(PaycontrolProperties.Auth.Firebase cfg) throws IOException {
        GoogleCredentials credentials;
        if (StringUtils.hasText(cfg.credentialsJson())) {
            try (InputStream in = new ByteArrayInputStream(cfg.credentialsJson().getBytes(StandardCharsets.UTF_8))) {
                credentials = GoogleCredentials.fromStream(in);
            }
        } else if (StringUtils.hasText(cfg.credentialsPath())) {
            try (InputStream in = new FileInputStream(cfg.credentialsPath())) {
                credentials = GoogleCredentials.fromStream(in);
            }
        } else {
            // Application Default Credentials: util en entornos gestionados.
            credentials = GoogleCredentials.getApplicationDefault();
        }
        return credentials;
    }

    @Override
    public VerifiedIdentity verify(String rawToken) throws InvalidTokenException {
        if (firebaseAuth == null) {
            throw new InvalidTokenException(
                    "El proveedor de identidad no esta configurado en este entorno");
        }
        try {
            // checkRevoked = true: una sesion revocada deja de valer de inmediato.
            FirebaseToken token = firebaseAuth.verifyIdToken(rawToken, true);
            return new VerifiedIdentity(
                    token.getUid(),
                    normalizeEmail(token.getEmail()),
                    StringUtils.hasText(token.getName()) ? token.getName() : normalizeEmail(token.getEmail()),
                    token.isEmailVerified(),
                    secondFactorPresent(token),
                    token.getClaims().get("auth_time") instanceof Number n ? n.longValue() : null);
        } catch (FirebaseAuthException e) {
            throw new InvalidTokenException("Token de Firebase invalido: " + e.getAuthErrorCode(), e);
        } catch (IllegalArgumentException e) {
            throw new InvalidTokenException("Token de Firebase malformado", e);
        }
    }

    /**
     * Firebase incluye {@code firebase.sign_in_second_factor} unicamente cuando la sesion
     * completo un segundo factor. Tambien se acepta la presencia de {@code second_factor_identifier}.
     */
    @SuppressWarnings("unchecked")
    private static boolean secondFactorPresent(FirebaseToken token) {
        Object firebaseClaim = token.getClaims().get("firebase");
        if (firebaseClaim instanceof Map<?, ?> map) {
            Object factor = ((Map<String, Object>) map).get("sign_in_second_factor");
            if (factor instanceof String s && StringUtils.hasText(s)) {
                return true;
            }
            Object identifier = ((Map<String, Object>) map).get("second_factor_identifier");
            return identifier instanceof String s2 && StringUtils.hasText(s2);
        }
        return false;
    }

    private static String normalizeEmail(String email) {
        return email == null ? null : email.trim().toLowerCase(java.util.Locale.ROOT);
    }

    @Override
    public String providerName() {
        return "firebase";
    }

    /** Expuesto para operaciones administrativas (revocar sesiones, asignar custom claims). */
    public FirebaseAuth auth() {
        return firebaseAuth;
    }

    private void exigirOperativo() throws InvalidTokenException {
        if (firebaseAuth == null) {
            throw new InvalidTokenException("Firebase Admin no esta configurado en este entorno");
        }
    }

    public void revokeSessions(String uid) throws InvalidTokenException {
        exigirOperativo();
        try {
            firebaseAuth.revokeRefreshTokens(uid);
        } catch (FirebaseAuthException e) {
            throw new InvalidTokenException("No se pudieron revocar las sesiones de " + uid, e);
        }
    }

    public void setRoles(String uid, List<String> roles) throws InvalidTokenException {
        exigirOperativo();
        try {
            firebaseAuth.setCustomUserClaims(uid, Map.of("roles", roles));
        } catch (FirebaseAuthException e) {
            throw new InvalidTokenException("No se pudieron asignar roles a " + uid, e);
        }
    }
}
