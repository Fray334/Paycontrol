-- Permite volver a sembrar un refresh token desde la configuracion.
--
-- El problema: los refresh tokens de Microsoft rotan en cada renovacion, asi que el valor bueno
-- vive en la base de datos, no en el archivo de configuracion. Pero cuando uno caduca o Entra ID
-- revoca la familia, hace falta inyectar uno nuevo desde fuera, y hasta ahora no habia forma:
-- la siembra solo ocurria si la fila no existia, asi que editar .env y reiniciar no hacia nada.
--
-- Aceptar siempre el valor configurado tampoco sirve: en el siguiente arranque pisaria el token
-- ya rotado —que es el unico valido— con el del archivo, que a esas alturas esta caducado.
--
-- 'semilla_hash' resuelve las dos cosas guardando la huella del ultimo valor adoptado desde
-- configuracion. La regla queda: se adopta cuando lo configurado NO coincide con esa huella, es
-- decir, cuando una persona ha puesto algo nuevo en el archivo. Mientras no cambie, manda la
-- base de datos y la rotacion automatica sigue su curso.
--
-- Se guarda la huella y no el valor para no tener el mismo secreto escrito dos veces en la fila.

ALTER TABLE ms_credential ADD COLUMN semilla_hash TEXT;

COMMENT ON COLUMN ms_credential.semilla_hash IS
    'SHA-256 del ultimo refresh token adoptado desde la configuracion. Si el valor configurado '
    'tiene otra huella, es que alguien puso uno nuevo a proposito y se adopta.';

-- Las filas existentes quedan con NULL, lo que hace que el proximo arranque adopte lo que haya
-- configurado. Es justo lo que se necesita: los tres tokens actuales estan caducados.
