package com.dpworld.paycontrol.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.Instant;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * Una factura individual detectada dentro de un archivo. Un mismo PDF puede contener varias,
 * por eso la relacion con el envio es uno a muchos.
 *
 * <p>Se conserva la respuesta cruda del modelo para poder auditar una extraccion incorrecta
 * sin tener que reprocesar el documento.
 */
@Entity
@Table(name = "factura_extraida")
public class FacturaExtraida {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "anticipo_sp_id", nullable = false)
    private Long anticipoSpId;

    @Column(name = "envio_id")
    private Long envioId;

    @Column(name = "archivo_nombre", nullable = false)
    private String archivoNombre;

    @Column(name = "numero_factura")
    private String numeroFactura;

    private BigDecimal total;

    @Column(name = "shipping_reference")
    private String shippingReference;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "respuesta_cruda", columnDefinition = "jsonb")
    private String respuestaCruda;

    @Column(name = "creado_en", nullable = false)
    private Instant creadoEn = Instant.now();

    public Long getId() {
        return id;
    }

    public Long getAnticipoSpId() {
        return anticipoSpId;
    }

    public void setAnticipoSpId(Long anticipoSpId) {
        this.anticipoSpId = anticipoSpId;
    }

    public Long getEnvioId() {
        return envioId;
    }

    public void setEnvioId(Long envioId) {
        this.envioId = envioId;
    }

    public String getArchivoNombre() {
        return archivoNombre;
    }

    public void setArchivoNombre(String archivoNombre) {
        this.archivoNombre = archivoNombre;
    }

    public String getNumeroFactura() {
        return numeroFactura;
    }

    public void setNumeroFactura(String numeroFactura) {
        this.numeroFactura = numeroFactura;
    }

    public BigDecimal getTotal() {
        return total;
    }

    public void setTotal(BigDecimal total) {
        this.total = total;
    }

    public String getShippingReference() {
        return shippingReference;
    }

    public void setShippingReference(String shippingReference) {
        this.shippingReference = shippingReference;
    }

    public String getRespuestaCruda() {
        return respuestaCruda;
    }

    public void setRespuestaCruda(String respuestaCruda) {
        this.respuestaCruda = respuestaCruda;
    }

    public Instant getCreadoEn() {
        return creadoEn;
    }

    public void setCreadoEn(Instant creadoEn) {
        this.creadoEn = creadoEn;
    }
}
