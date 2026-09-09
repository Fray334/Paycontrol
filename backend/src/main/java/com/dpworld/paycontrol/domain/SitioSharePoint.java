package com.dpworld.paycontrol.domain;

/**
 * Sitio de SharePoint del que procede un LookupId de persona.
 *
 * <p>Cada sitio mantiene su propia 'User Information List' y numera a las personas por su
 * cuenta: la misma persona puede ser la 473 en un sitio y la 38 en el otro. El numero por si
 * solo no identifica a nadie; solo significa algo junto al sitio que lo emitio.
 *
 * <p>Mezclar ambas numeraciones no da error: escribe en un campo de persona el identificador
 * de <em>otra</em> persona, que existe y es valida, asi que SharePoint lo acepta sin
 * protestar y el anticipo queda asignado a quien no corresponde.
 */
public enum SitioSharePoint {

    /** Lista de anticipos. Es donde se escriben Aprobadores y Asignado_a. */
    ANTICIPOS,

    /** Lista de cuentas bancarias. De aqui se lee la columna de persona Aprobador_claims. */
    CUENTAS
}
