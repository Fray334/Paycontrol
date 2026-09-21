package com.dpworld.paycontrol.security;

import java.util.Collection;
import java.util.List;
import java.util.Set;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.UserDetails;

/**
 * Identidad del usuario ya verificada, independiente del proveedor (Firebase o Entra ID).
 * El email de aqui es el que se graba en Email_usuario / Email_agencia: proviene del token
 * firmado, nunca de un campo enviado por el cliente.
 */
public record AuthenticatedUser(
        String subject,
        String email,
        String displayName,
        boolean emailVerified,
        boolean mfaSatisfied,
        Set<Role> roles) implements UserDetails {

    public enum Role {
        SOLICITANTE,
        /** Revisa la factura rendida y adjunta el acta y la orden de compra. */
        COSTOS,
        /** Verifica contra sus sistemas antes de pasar a contabilidad. */
        MESA_PARTES,
        /** Cierra la rendicion dejando el estado final en SharePoint. */
        CONTABILIDAD,
        /** Solo lectura: abre el tablero de pendientes por rendir. Lo conceden los administradores. */
        TABLERO,
        ADMIN;

        public String authority() {
            return "ROLE_" + name();
        }
    }

    public boolean isAdmin() {
        return roles.contains(Role.ADMIN);
    }

    /**
     * Cierto si puede actuar con ese rol.
     *
     * <p>El administrador general los cubre todos a proposito: necesita poder recorrer el flujo
     * completo para probarlo y para desatascar un expediente cuando falta la persona del area.
     */
    public boolean tieneRol(Role rol) {
        return roles.contains(rol) || isAdmin();
    }

    @Override
    public Collection<? extends GrantedAuthority> getAuthorities() {
        return roles.stream().map(r -> (GrantedAuthority) new SimpleGrantedAuthority(r.authority())).toList();
    }

    @Override
    public String getPassword() {
        return null;
    }

    @Override
    public String getUsername() {
        return email;
    }

    public static AuthenticatedUser solicitante(String subject, String email, String name,
                                                boolean emailVerified, boolean mfa) {
        return new AuthenticatedUser(subject, email, name, emailVerified, mfa, Set.of(Role.SOLICITANTE));
    }

    public AuthenticatedUser withRoles(Set<Role> newRoles) {
        return new AuthenticatedUser(subject, email, displayName, emailVerified, mfaSatisfied, newRoles);
    }

    public List<String> authorityNames() {
        return roles.stream().map(Role::authority).toList();
    }
}
