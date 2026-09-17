package com.dpworld.paycontrol.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.Instant;

/**
 * Espejo local de un elemento de la lista 'ANTICIPOS_Pruebas power apps'.
 * La clave primaria es el ID que asigna SharePoint, no un identificador propio: asi el
 * espejo nunca puede divergir en identidad respecto de la fuente de verdad.
 */
@Entity
@Table(name = "anticipo")
public class Anticipo {

    @Id
    @Column(name = "sp_id")
    private Long spId;

    private String titulo;

    @Column(name = "email_usuario")
    private String emailUsuario;

    private Instant fecha;
    private String solicitante;
    private String concepto;

    @Column(name = "razon_social")
    private String razonSocial;

    @Column(name = "ruc_beneficiario")
    private String rucBeneficiario;

    private String moneda;
    private BigDecimal importe;

    @Column(name = "cuenta_corriente")
    private String cuentaCorriente;

    @Column(name = "tipo_operacion")
    private String tipoOperacion;

    /** Columna de eleccion 'Sede' (CLL o PAI). Vacia en lo anterior a 2026-09-14. */
    private String sede;

    /** Columna interna 'Referencia' de SharePoint. Contiene el BL. */
    @Column(name = "referencia_bl")
    private String referenciaBl;

    /** Columna interna 'REFERENCIA_BK'. Contiene el BK o la linea de budget segun el area. */
    @Column(name = "referencia_bk")
    private String referenciaBk;

    private String cliente;

    @Column(name = "factura_subida", nullable = false)
    private boolean facturaSubida;

    @Column(name = "pdf_generado", nullable = false)
    private boolean pdfGenerado;

    @Column(name = "constancia_enviada", nullable = false)
    private boolean constanciaEnviada;

    private String integral;

    @Column(name = "codigo_anticipo")
    private String codigoAnticipo;

    @Column(name = "n_factura")
    private String nFactura;

    private String estado;
    private String observaciones;

    @Column(name = "asume_logistics")
    private String asumeLogistics;

    @Column(name = "tipo_anticipo")
    private String tipoAnticipo;

    @Column(name = "status_aprob")
    private String statusAprob;

    @Column(name = "decision_tomada")
    private Integer decisionTomada;

    @Column(name = "area_general")
    private String areaGeneral;

    private String area;

    @Column(name = "email_agencia")
    private String emailAgencia;

    @Column(name = "historial_aprobacion")
    private String historialAprobacion;

    /**
     * Numero de documentos replicados. Lo recalcula {@code DocumentoService} al repasar el
     * catalogo. El valor heredado del CSV era la columna "Datos adjuntos", un indicador si/no,
     * de modo que un anticipo con cuatro archivos figuraba con uno.
     */
    @Column(name = "adjuntos_count", nullable = false)
    private int adjuntosCount;

    /** Ultima vez que se enumeraron los adjuntos del elemento en SharePoint. */
    @Column(name = "documentos_revisados_en")
    private java.time.Instant documentosRevisadosEn;

    @Column(name = "sp_created")
    private Instant spCreated;

    @Column(name = "sp_modified")
    private Instant spModified;

    @Column(name = "sp_etag")
    private String spEtag;

    @Column(name = "sincronizado_en", nullable = false)
    private Instant sincronizadoEn = Instant.now();

    @Column(name = "creado_en", nullable = false)
    private Instant creadoEn = Instant.now();

    @Column(name = "actualizado_en", nullable = false)
    private Instant actualizadoEn = Instant.now();

    @PreUpdate
    void onUpdate() {
        this.actualizadoEn = Instant.now();
    }

    public Long getSpId() {
        return spId;
    }

    public void setSpId(Long spId) {
        this.spId = spId;
    }

    public String getTitulo() {
        return titulo;
    }

    public void setTitulo(String titulo) {
        this.titulo = titulo;
    }

    public String getEmailUsuario() {
        return emailUsuario;
    }

    public void setEmailUsuario(String emailUsuario) {
        this.emailUsuario = emailUsuario;
    }

    public Instant getFecha() {
        return fecha;
    }

    public void setFecha(Instant fecha) {
        this.fecha = fecha;
    }

    public String getSolicitante() {
        return solicitante;
    }

    public void setSolicitante(String solicitante) {
        this.solicitante = solicitante;
    }

    public String getConcepto() {
        return concepto;
    }

    public void setConcepto(String concepto) {
        this.concepto = concepto;
    }

    public String getRazonSocial() {
        return razonSocial;
    }

    public void setRazonSocial(String razonSocial) {
        this.razonSocial = razonSocial;
    }

    public String getRucBeneficiario() {
        return rucBeneficiario;
    }

    public void setRucBeneficiario(String rucBeneficiario) {
        this.rucBeneficiario = rucBeneficiario;
    }

    public String getMoneda() {
        return moneda;
    }

    public void setMoneda(String moneda) {
        this.moneda = moneda;
    }

    public BigDecimal getImporte() {
        return importe;
    }

    public void setImporte(BigDecimal importe) {
        this.importe = importe;
    }

    public String getCuentaCorriente() {
        return cuentaCorriente;
    }

    public void setCuentaCorriente(String cuentaCorriente) {
        this.cuentaCorriente = cuentaCorriente;
    }

    public String getTipoOperacion() {
        return tipoOperacion;
    }

    public void setTipoOperacion(String tipoOperacion) {
        this.tipoOperacion = tipoOperacion;
    }

    public String getSede() {
        return sede;
    }

    public void setSede(String sede) {
        this.sede = sede;
    }

    public String getReferenciaBl() {
        return referenciaBl;
    }

    public void setReferenciaBl(String referenciaBl) {
        this.referenciaBl = referenciaBl;
    }

    public String getReferenciaBk() {
        return referenciaBk;
    }

    public void setReferenciaBk(String referenciaBk) {
        this.referenciaBk = referenciaBk;
    }

    public String getCliente() {
        return cliente;
    }

    public void setCliente(String cliente) {
        this.cliente = cliente;
    }

    public boolean isFacturaSubida() {
        return facturaSubida;
    }

    public void setFacturaSubida(boolean facturaSubida) {
        this.facturaSubida = facturaSubida;
    }

    public boolean isPdfGenerado() {
        return pdfGenerado;
    }

    public void setPdfGenerado(boolean pdfGenerado) {
        this.pdfGenerado = pdfGenerado;
    }

    public boolean isConstanciaEnviada() {
        return constanciaEnviada;
    }

    public void setConstanciaEnviada(boolean constanciaEnviada) {
        this.constanciaEnviada = constanciaEnviada;
    }

    public String getIntegral() {
        return integral;
    }

    public void setIntegral(String integral) {
        this.integral = integral;
    }

    public String getCodigoAnticipo() {
        return codigoAnticipo;
    }

    public void setCodigoAnticipo(String codigoAnticipo) {
        this.codigoAnticipo = codigoAnticipo;
    }

    public String getNFactura() {
        return nFactura;
    }

    public void setNFactura(String nFactura) {
        this.nFactura = nFactura;
    }

    public String getEstado() {
        return estado;
    }

    public void setEstado(String estado) {
        this.estado = estado;
    }

    public String getObservaciones() {
        return observaciones;
    }

    public void setObservaciones(String observaciones) {
        this.observaciones = observaciones;
    }

    public String getAsumeLogistics() {
        return asumeLogistics;
    }

    public void setAsumeLogistics(String asumeLogistics) {
        this.asumeLogistics = asumeLogistics;
    }

    public String getTipoAnticipo() {
        return tipoAnticipo;
    }

    public void setTipoAnticipo(String tipoAnticipo) {
        this.tipoAnticipo = tipoAnticipo;
    }

    public String getStatusAprob() {
        return statusAprob;
    }

    public void setStatusAprob(String statusAprob) {
        this.statusAprob = statusAprob;
    }

    public Integer getDecisionTomada() {
        return decisionTomada;
    }

    public void setDecisionTomada(Integer decisionTomada) {
        this.decisionTomada = decisionTomada;
    }

    public String getAreaGeneral() {
        return areaGeneral;
    }

    public void setAreaGeneral(String areaGeneral) {
        this.areaGeneral = areaGeneral;
    }

    public String getArea() {
        return area;
    }

    public void setArea(String area) {
        this.area = area;
    }

    public String getEmailAgencia() {
        return emailAgencia;
    }

    public void setEmailAgencia(String emailAgencia) {
        this.emailAgencia = emailAgencia;
    }

    public String getHistorialAprobacion() {
        return historialAprobacion;
    }

    public void setHistorialAprobacion(String historialAprobacion) {
        this.historialAprobacion = historialAprobacion;
    }

    public int getAdjuntosCount() {
        return adjuntosCount;
    }

    public java.time.Instant getDocumentosRevisadosEn() {
        return documentosRevisadosEn;
    }

    public void setDocumentosRevisadosEn(java.time.Instant documentosRevisadosEn) {
        this.documentosRevisadosEn = documentosRevisadosEn;
    }

    public void setAdjuntosCount(int adjuntosCount) {
        this.adjuntosCount = adjuntosCount;
    }

    public Instant getSpCreated() {
        return spCreated;
    }

    public void setSpCreated(Instant spCreated) {
        this.spCreated = spCreated;
    }

    public Instant getSpModified() {
        return spModified;
    }

    public void setSpModified(Instant spModified) {
        this.spModified = spModified;
    }

    public String getSpEtag() {
        return spEtag;
    }

    public void setSpEtag(String spEtag) {
        this.spEtag = spEtag;
    }

    public Instant getSincronizadoEn() {
        return sincronizadoEn;
    }

    public void setSincronizadoEn(Instant sincronizadoEn) {
        this.sincronizadoEn = sincronizadoEn;
    }

    public Instant getCreadoEn() {
        return creadoEn;
    }

    public void setCreadoEn(Instant creadoEn) {
        this.creadoEn = creadoEn;
    }

    public Instant getActualizadoEn() {
        return actualizadoEn;
    }

    public void setActualizadoEn(Instant actualizadoEn) {
        this.actualizadoEn = actualizadoEn;
    }
}
