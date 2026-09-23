-- Dos tipos de evento nuevos en el expediente: la correccion de datos de un anticipo devuelto por
-- Costos (EDICION) y la respuesta a una observacion sin factura nueva (RESPUESTA).
--
-- Se anadieron en codigo el 21/09 sin ampliar esta restriccion, y la insercion fallaba. Como la
-- escritura en SharePoint iba antes que el evento, el cambio llegaba a SharePoint y la aplicacion
-- respondia con error: justo lo que no debe pasar con la fuente de verdad.

ALTER TABLE expediente_evento DROP CONSTRAINT evento_tipo_valido;
ALTER TABLE expediente_evento ADD CONSTRAINT evento_tipo_valido CHECK (tipo IN (
    'ENVIO', 'OBSERVACION', 'SUBSANACION', 'VISTO_BUENO', 'DEVOLUCION', 'CIERRE', 'REVERSION',
    'EDICION', 'RESPUESTA'));
