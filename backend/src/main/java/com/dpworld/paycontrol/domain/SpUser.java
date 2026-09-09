package com.dpworld.paycontrol.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;
import java.time.Instant;

/**
 * Cache del LookupId que SharePoint asigna a cada persona en su 'User Information List'.
 * Las columnas de tipo persona (Aprobadores, Asignado_a) se escriben por ese id numerico,
 * no por correo, y resolverlo en cada solicitud seria una llamada de red innecesaria.
 *
 * <p>La clave incluye el sitio a proposito: ver {@link SitioSharePoint}.
 */
@Entity
@Table(name = "sp_user")
@IdClass(SpUserId.class)
public class SpUser {

    @Id
    @Enumerated(EnumType.STRING)
    @Column(name = "sitio", nullable = false)
    private SitioSharePoint sitio;

    @Id
    private String email;

    @Column(name = "lookup_id", nullable = false)
    private Integer lookupId;

    @Column(name = "display_name")
    private String displayName;

    @Column(name = "actualizado_en", nullable = false)
    private Instant actualizadoEn = Instant.now();

    public SpUser() {
    }

    public SpUser(SitioSharePoint sitio, String email, Integer lookupId, String displayName) {
        this.sitio = sitio;
        this.email = email;
        this.lookupId = lookupId;
        this.displayName = displayName;
    }

    public SitioSharePoint getSitio() {
        return sitio;
    }

    public void setSitio(SitioSharePoint sitio) {
        this.sitio = sitio;
    }

    public String getEmail() {
        return email;
    }

    public void setEmail(String email) {
        this.email = email;
    }

    public Integer getLookupId() {
        return lookupId;
    }

    public void setLookupId(Integer lookupId) {
        this.lookupId = lookupId;
    }

    public String getDisplayName() {
        return displayName;
    }

    public void setDisplayName(String displayName) {
        this.displayName = displayName;
    }

    public Instant getActualizadoEn() {
        return actualizadoEn;
    }

    public void setActualizadoEn(Instant actualizadoEn) {
        this.actualizadoEn = actualizadoEn;
    }
}
