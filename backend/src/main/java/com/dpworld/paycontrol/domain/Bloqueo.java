package com.dpworld.paycontrol.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * Impedimento activo para que un usuario registre nuevas solicitudes.
 * Se levanta automaticamente cuando el usuario resuelve sus pendientes, o manualmente
 * cuando un administrador acepta una apelacion.
 */
@Entity
@Table(name = "bloqueo")
public class Bloqueo {

    public static final String MOTIVO_PENDIENTES = "PENDIENTES_SIN_RENDIR";
    public static final String MOTIVO_MANUAL = "BLOQUEO_MANUAL";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "email_usuario", nullable = false)
    private String emailUsuario;

    @Column(nullable = false)
    private String motivo;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(columnDefinition = "jsonb")
    private String detalle;

    @Column(nullable = false)
    private boolean activo = true;

    @Column(name = "creado_en", nullable = false)
    private Instant creadoEn = Instant.now();

    @Column(name = "resuelto_en")
    private Instant resueltoEn;

    @Column(name = "resuelto_por")
    private String resueltoPor;

    @Column(name = "nota_resolucion")
    private String notaResolucion;

    public Long getId() {
        return id;
    }

    public String getEmailUsuario() {
        return emailUsuario;
    }

    public void setEmailUsuario(String emailUsuario) {
        this.emailUsuario = emailUsuario;
    }

    public String getMotivo() {
        return motivo;
    }

    public void setMotivo(String motivo) {
        this.motivo = motivo;
    }

    public String getDetalle() {
        return detalle;
    }

    public void setDetalle(String detalle) {
        this.detalle = detalle;
    }

    public boolean isActivo() {
        return activo;
    }

    public void setActivo(boolean activo) {
        this.activo = activo;
    }

    public Instant getCreadoEn() {
        return creadoEn;
    }

    public void setCreadoEn(Instant creadoEn) {
        this.creadoEn = creadoEn;
    }

    public Instant getResueltoEn() {
        return resueltoEn;
    }

    public void setResueltoEn(Instant resueltoEn) {
        this.resueltoEn = resueltoEn;
    }

    public String getResueltoPor() {
        return resueltoPor;
    }

    public void setResueltoPor(String resueltoPor) {
        this.resueltoPor = resueltoPor;
    }

    public String getNotaResolucion() {
        return notaResolucion;
    }

    public void setNotaResolucion(String notaResolucion) {
        this.notaResolucion = notaResolucion;
    }
}
