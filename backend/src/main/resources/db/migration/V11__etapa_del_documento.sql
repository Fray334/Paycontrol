-- En que etapa del recorrido se aporto cada documento.
--
-- Sin este dato, "solo se corrige lo propio mientras el expediente siga en tus manos" no se
-- puede comprobar: el servicio solo sabia quien subio el archivo y que rol tiene ahora quien
-- intenta borrarlo. Con una cuenta que acumula varios roles —lo normal en pruebas y en la
-- administracion— eso permitia retirar un acta puesta por Costos cuando el expediente ya
-- estaba en Mesa de Partes, que es justo lo que la regla pretende impedir.
--
-- Ahora la condicion es una comparacion directa: la etapa que lo aporto tiene que ser la que
-- lo tiene ahora.
ALTER TABLE documento ADD COLUMN subido_en_etapa TEXT;

-- El historico se reparte por el tipo, que es lo unico que lo distingue: el acta y la orden de
-- compra solo las pone Costos; la factura y el resto nacen en la rendicion.
UPDATE documento
SET subido_en_etapa = CASE
    WHEN tipo IN ('ACTA', 'ORDEN_COMPRA') THEN 'COSTOS'
    ELSE 'RENDIDOR'
END;

ALTER TABLE documento ALTER COLUMN subido_en_etapa SET NOT NULL;

ALTER TABLE documento ADD CONSTRAINT documento_etapa_valida CHECK (subido_en_etapa IN (
    'RENDIDOR', 'COSTOS', 'MESA_PARTES', 'CONTABILIDAD'));
