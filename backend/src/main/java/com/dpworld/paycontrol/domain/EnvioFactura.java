package com.dpworld.paycontrol.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.Instant;

/**
 * Un intento de rendicion de facturas sobre un anticipo, con el resultado de la
 * conciliacion entre lo facturado y lo anticipado.
 *
 * <p>El estado {@code CONFIRMACION_REQUERIDA} representa el caso en que la lectura
 * automatica detecta una discrepancia de monto o de BL: el envio queda en espera hasta que
 * el usuario confirme explicitamente que desea continuar.
 */
@Entity
@Table(name = "envio_factura")
public class EnvioFactura {

    public static final String PENDIENTE = "PENDIENTE";
    public static final String CONFIRMACION_REQUERIDA = "CONFIRMACION_REQUERIDA";
    public static final String COMPLETADO = "COMPLETADO";
    public static final String FALLIDO = "FALLIDO";
    public static final String CANCELADO = "CANCELADO";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "anticipo_sp_id", nullable = false)
    private Long anticipoSpId;

    @Column(name = "email_usuario", nullable = false)
    private String emailUsuario;

    @Column(nullable = false)
    private int archivos;

    @Column(name = "total_extraido")
    private BigDecimal totalExtraido;

    @Column(name = "importe_anticipo")
    private BigDecimal importeAnticipo;

    private BigDecimal diferencia;

    @Column(name = "monto_coincide")
    private Boolean montoCoincide;

    @Column(name = "bl_coincide")
    private Boolean blCoincide;

    @Column(name = "referencias_extraidas")
    private String referenciasExtraidas;

    @Column(name = "numeros_factura")
    private String numerosFactura;

    @Column(name = "requirio_confirmacion", nullable = false)
    private boolean requirioConfirmacion;

    @Column(name = "confirmado_por_usuario", nullable = false)
    private boolean confirmadoPorUsuario;

    @Column(nullable = false)
    private String estado = PENDIENTE;

    private String error;

    /** Comentario opcional de quien rinde. Solo interno: no se escribe en SharePoint. */
    private String comentario;

    @Column(name = "creado_en", nullable = false)
    private Instant creadoEn = Instant.now();

    @Column(name = "completado_en")
    private Instant completadoEn;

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

    public int getArchivos() {
        return archivos;
    }

    public void setArchivos(int archivos) {
        this.archivos = archivos;
    }

    public BigDecimal getTotalExtraido() {
        return totalExtraido;
    }

    public void setTotalExtraido(BigDecimal totalExtraido) {
        this.totalExtraido = totalExtraido;
    }

    public BigDecimal getImporteAnticipo() {
        return importeAnticipo;
    }

    public void setImporteAnticipo(BigDecimal importeAnticipo) {
        this.importeAnticipo = importeAnticipo;
    }

    public BigDecimal getDiferencia() {
        return diferencia;
    }

    public void setDiferencia(BigDecimal diferencia) {
        this.diferencia = diferencia;
    }

    public Boolean getMontoCoincide() {
        return montoCoincide;
    }

    public void setMontoCoincide(Boolean montoCoincide) {
        this.montoCoincide = montoCoincide;
    }

    public Boolean getBlCoincide() {
        return blCoincide;
    }

    public void setBlCoincide(Boolean blCoincide) {
        this.blCoincide = blCoincide;
    }

    public String getReferenciasExtraidas() {
        return referenciasExtraidas;
    }

    public void setReferenciasExtraidas(String referenciasExtraidas) {
        this.referenciasExtraidas = referenciasExtraidas;
    }

    public String getNumerosFactura() {
        return numerosFactura;
    }

    public void setNumerosFactura(String numerosFactura) {
        this.numerosFactura = numerosFactura;
    }

    public boolean isRequirioConfirmacion() {
        return requirioConfirmacion;
    }

    public void setRequirioConfirmacion(boolean requirioConfirmacion) {
        this.requirioConfirmacion = requirioConfirmacion;
    }

    public boolean isConfirmadoPorUsuario() {
        return confirmadoPorUsuario;
    }

    public void setConfirmadoPorUsuario(boolean confirmadoPorUsuario) {
        this.confirmadoPorUsuario = confirmadoPorUsuario;
    }

    public String getEstado() {
        return estado;
    }

    public void setEstado(String estado) {
        this.estado = estado;
    }

    public String getError() {
        return error;
    }

    public void setError(String error) {
        this.error = error;
    }

    public Instant getCreadoEn() {
        return creadoEn;
    }

    public void setCreadoEn(Instant creadoEn) {
        this.creadoEn = creadoEn;
    }

    public Instant getCompletadoEn() {
        return completadoEn;
    }

    public void setCompletadoEn(Instant completadoEn) {
        this.completadoEn = completadoEn;
    }

    public String getComentario() {
        return comentario;
    }

    public void setComentario(String comentario) {
        this.comentario = comentario;
    }
}
