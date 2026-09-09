package com.dpworld.paycontrol.domain;

import java.io.Serializable;
import java.util.Objects;

/**
 * Clave compuesta de {@link SpUser}. El correo no basta: identifica a la persona, pero no al
 * numero que le corresponde, que depende del sitio.
 */
public class SpUserId implements Serializable {

    private SitioSharePoint sitio;
    private String email;

    public SpUserId() {
    }

    public SpUserId(SitioSharePoint sitio, String email) {
        this.sitio = sitio;
        this.email = email;
    }

    public SitioSharePoint getSitio() {
        return sitio;
    }

    public String getEmail() {
        return email;
    }

    @Override
    public boolean equals(Object otro) {
        if (this == otro) {
            return true;
        }
        if (!(otro instanceof SpUserId id)) {
            return false;
        }
        return sitio == id.sitio && Objects.equals(email, id.email);
    }

    @Override
    public int hashCode() {
        return Objects.hash(sitio, email);
    }
}
