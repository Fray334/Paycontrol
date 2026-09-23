-- Evento SINCRONIZACION: el expediente cambia porque SharePoint cambio fuera de PayControl.
--
-- El expediente solo seguia a SharePoint al nacer. Si despues alguien cambiaba el Estado desde la
-- Power App o editando la lista —cerrar en Contabilidad, devolver a revision—, el espejo se
-- actualizaba pero el expediente no. El 23/09/2026 habia 264 desalineados: unos 240 cerrados en
-- SharePoint que seguian en la bandeja de Costos, y anticipos «En revision» mostrados «En costos».

ALTER TABLE expediente_evento DROP CONSTRAINT evento_tipo_valido;
ALTER TABLE expediente_evento ADD CONSTRAINT evento_tipo_valido CHECK (tipo IN (
    'ENVIO', 'OBSERVACION', 'SUBSANACION', 'VISTO_BUENO', 'DEVOLUCION', 'CIERRE', 'REVERSION',
    'EDICION', 'RESPUESTA', 'SINCRONIZACION'));
