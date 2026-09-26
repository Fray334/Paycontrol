package com.dpworld.paycontrol.web.dto;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;

/**
 * Datos que envia el formulario de solicitud.
 *
 * <p>La validacion sigue el criterio de lista blanca que pide el informe de seguridad: cada
 * campo declara longitud maxima y, cuando el dominio es cerrado, una expresion regular que
 * acota los caracteres admitidos. Los valores de catalogo (area, concepto, beneficiario,
 * cliente) se verifican ademas contra la base de datos en
 * {@link com.dpworld.paycontrol.service.SolicitudService}: que el formato sea correcto no
 * implica que el valor exista.
 *
 * <p>Deliberadamente NO se aceptan del cliente: la fecha, el correo del usuario, el correo
 * de agencia, el RUC del beneficiario, el codigo de anticipo, el estado ni los aprobadores.
 * Todos ellos los deriva el servidor.
 */
public record SolicitudAnticipoRequest(

        @NotBlank(message = "El área general es obligatoria")
        @Size(max = 60)
        @Pattern(regexp = "[A-Z_]{2,60}", message = "Área general no válida")
        String areaGeneral,

        @Size(max = 80)
        @Pattern(regexp = "|[\\p{L}0-9 .()/-]{1,80}", message = "Área no válida")
        String area,

        @NotBlank(message = "El solicitante es obligatorio")
        @Size(max = 120)
        @Pattern(regexp = "[\\p{L} .'-]{2,120}", message = "Nombre de solicitante no válido")
        String solicitante,

        @NotBlank(message = "El concepto es obligatorio")
        @Size(max = 120)
        String concepto,

        /** Texto libre habilitado solo cuando el concepto elegido lo permite. */
        @Size(max = 120)
        @Pattern(regexp = "|[\\p{L}0-9 .,()/#&-]{1,120}", message = "Concepto personalizado no válido")
        String conceptoPersonalizado,

        @NotBlank(message = "La razón social del beneficiario es obligatoria")
        @Size(max = 255)
        String razonSocial,

        @NotBlank(message = "La moneda es obligatoria")
        @Pattern(regexp = "US\\$|S/", message = "La moneda debe ser US$ o S/")
        String moneda,

        @NotNull(message = "El importe es obligatorio")
        @DecimalMin(value = "0.01", message = "El importe debe ser mayor que cero")
        @DecimalMax(value = "9999999.99", message = "El importe supera el máximo permitido")
        @Digits(integer = 7, fraction = 2, message = "El importe admite como máximo 2 decimales")
        BigDecimal importe,

        /** Solo se respeta si el beneficiario no tiene cuenta registrada. */
        @Size(max = 80)
        @Pattern(regexp = "|[A-Za-z0-9 .\\-/]{1,80}", message = "Número de cuenta no válido")
        String cuentaCorriente,

        @Size(max = 40)
        @Pattern(regexp = "|[\\p{L} ]{1,40}", message = "Tipo de operación no válido")
        String tipoOperacion,

        @NotBlank(message = "Debe indicar si Logistics asume el gasto")
        @Pattern(regexp = "Si|No", message = "Asume Logistics debe ser Si o No")
        String asumeLogistics,

        @NotBlank(message = "La referencia (BL) es obligatoria")
        @Size(max = 255)
        @Pattern(regexp = "[A-Za-z0-9 .,\\-_/]{1,255}", message = "Referencia/BL no válido")
        String referenciaBl,

        @Size(max = 255)
        @Pattern(regexp = "|[A-Za-z0-9 .,\\-_/]{1,255}", message = "BK / línea de budget no válido")
        String referenciaBk,

        @Size(max = 255)
        String cliente,

        /** La obligatoriedad y la lista de sedes las comprueba el servicio contra {@code Sedes}. */
        @Size(max = 10)
        @Pattern(regexp = "|[A-Z]{2,10}", message = "Sede no válida")
        String sede,

        /**
         * «Pago por anticipo» o «Anticipo directo». Vacio cuenta como pago por anticipo: es lo que
         * eran todos hasta el 26/09/2026 y lo que sigue enviando un cliente antiguo.
         */
        @Size(max = 30)
        @Pattern(regexp = "|Pago por anticipo|Anticipo directo", message = "Tipo de anticipo no válido")
        String tipoAnticipo) {

    public static final String PAGO_POR_ANTICIPO = "Pago por anticipo";
    public static final String ANTICIPO_DIRECTO = "Anticipo directo";

    public boolean esDirecto() {
        return ANTICIPO_DIRECTO.equals(tipoAnticipo);
    }

    /** Concepto efectivo: el personalizado cuando el catalogo lo permite, si no el elegido. */
    public String conceptoEfectivo(boolean permiteTextoLibre) {
        if (permiteTextoLibre && conceptoPersonalizado != null && !conceptoPersonalizado.isBlank()) {
            return conceptoPersonalizado.trim();
        }
        return concepto == null ? null : concepto.trim();
    }
}
