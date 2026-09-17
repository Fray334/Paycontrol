-- Deshacer una accion de bandeja dentro de una ventana corta.
--
-- No se borra el evento equivocado: se anade uno nuevo que devuelve el expediente al estado
-- anterior. Es la misma razon por la que el historial es de solo-anadir — que una observacion
-- siga visible despues de subsanarla es lo que permite reconstruir por que un anticipo tardo
-- tres semanas. Un deshacer que borrase el rastro convertiria ese historial en algo que se
-- puede maquillar, y entonces deja de servir para discutir quien retraso que.
--
-- La ventana la aplica el servicio, no la base: aqui solo hace falta admitir el tipo nuevo.
ALTER TABLE expediente_evento DROP CONSTRAINT evento_tipo_valido;

ALTER TABLE expediente_evento ADD CONSTRAINT evento_tipo_valido CHECK (tipo IN (
    'ENVIO', 'OBSERVACION', 'SUBSANACION', 'VISTO_BUENO', 'DEVOLUCION', 'CIERRE', 'REVERSION'));
