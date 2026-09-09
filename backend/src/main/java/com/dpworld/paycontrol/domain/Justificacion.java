package com.dpworld.paycontrol.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

/**
 * Explicacion escrita por el solicitante cuando no puede adjuntar la factura de un anticipo.
 * Es la via alternativa a la rendicion: una justificacion aceptada deja de contar como
 * pendiente y por tanto deja de bloquear.
 */
@Entity
@Table(name = "justificacion")
public class Justificacion {

    public static final String PENDIENTE = "PENDIENTE";
    public static final String ACEPTADA = "ACEPTADA";
    public static final String RECHAZADA = "RECHAZADA";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "anticipo_sp_id", nullable = false)
    private Long anticipoSpId;

    @Column(name = "email_usuario", nullable = false)
    private String emailUsuario;

    @Column(nullable = false)
    private String texto;

    @Column(nullable = false)
    private String estado = PENDIENTE;

    @Column(name = "creado_en", nullable = false)
    private Instant creadoEn = Instant.now();

    @Column(name = "revisado_por")
    private String revisadoPor;

    @Column(name = "revisado_en")
    private Instant revisadoEn;

    @Column(name = "comentario_revision")
    private String comentarioRevision;

    public Long getId() {
        return id;
    }

    public Long getAnticipoSpId() {
        return anticipoSpId;
    }

    public void setAnticipoSpId(Long anticipoSpId) {
        this.anticipoSpId = anticipoSpId;
    }

    public String getEmailUsuario() {
        return emailUsuario;
    }

    public void setEmailUsuario(String emailUsuario) {
        this.emailUsuario = emailUsuario;
    }

    public String getTexto() {
        return texto;
    }

    public void setTexto(String texto) {
        this.texto = texto;
    }

    public String getEstado() {
        return estado;
    }

    public void setEstado(String estado) {
        this.estado = estado;
    }

    public Instant getCreadoEn() {
        return creadoEn;
    }

    public void setCreadoEn(Instant creadoEn) {
        this.creadoEn = creadoEn;
    }

    public String getRevisadoPor() {
        return revisadoPor;
    }

    public void setRevisadoPor(String revisadoPor) {
        this.revisadoPor = revisadoPor;
    }

    public Instant getRevisadoEn() {
        return revisadoEn;
    }

    public void setRevisadoEn(Instant revisadoEn) {
        this.revisadoEn = revisadoEn;
    }

    public String getComentarioRevision() {
        return comentarioRevision;
    }

    public void setComentarioRevision(String comentarioRevision) {
        this.comentarioRevision = comentarioRevision;
    }
}
