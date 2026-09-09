package com.dpworld.paycontrol.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

/**
 * Credencial de Microsoft por audiencia.
 *
 * <p>Entra ID rota el refresh token en cada canje: si no se persiste el nuevo, la cadena se
 * rompe en el siguiente intento. Por eso vive en base de datos y no en configuracion.
 */
@Entity
@Table(name = "ms_credential")
public class MsCredential {

    @Id
    @Column(name = "audiencia")
    private String audiencia;

    @Column(name = "client_id", nullable = false)
    private String clientId;

    @Column(nullable = false)
    private String scope;

    @Column(name = "refresh_token")
    private String refreshToken;

    @Column(name = "actualizado_en", nullable = false)
    private Instant actualizadoEn = Instant.now();

    @Column(name = "ultimo_error")
    private String ultimoError;

    @Column(name = "ultimo_error_en")
    private Instant ultimoErrorEn;

    /**
     * Huella del ultimo refresh token adoptado desde la configuracion.
     *
     * <p>Distingue "el archivo trae un token nuevo que hay que adoptar" de "el archivo trae el
     * mismo de siempre y el bueno es el que ya rotamos". Sin ella no se puede tener las dos cosas:
     * re-siembra manual cuando caduca, y rotacion automatica el resto del tiempo.
     */
    @Column(name = "semilla_hash")
    private String semillaHash;

    public String getAudiencia() {
        return audiencia;
    }

    public void setAudiencia(String audiencia) {
        this.audiencia = audiencia;
    }

    public String getClientId() {
        return clientId;
    }

    public void setClientId(String clientId) {
        this.clientId = clientId;
    }

    public String getScope() {
        return scope;
    }

    public void setScope(String scope) {
        this.scope = scope;
    }

    public String getRefreshToken() {
        return refreshToken;
    }

    public void setRefreshToken(String refreshToken) {
        this.refreshToken = refreshToken;
    }

    public Instant getActualizadoEn() {
        return actualizadoEn;
    }

    public void setActualizadoEn(Instant actualizadoEn) {
        this.actualizadoEn = actualizadoEn;
    }

    public String getUltimoError() {
        return ultimoError;
    }

    public void setUltimoError(String ultimoError) {
        this.ultimoError = ultimoError;
    }

    public Instant getUltimoErrorEn() {
        return ultimoErrorEn;
    }

    public void setUltimoErrorEn(Instant ultimoErrorEn) {
        this.ultimoErrorEn = ultimoErrorEn;
    }

    public String getSemillaHash() {
        return semillaHash;
    }

    public void setSemillaHash(String semillaHash) {
        this.semillaHash = semillaHash;
    }
}
