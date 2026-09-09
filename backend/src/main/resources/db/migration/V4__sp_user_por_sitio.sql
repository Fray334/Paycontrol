-- El LookupId de una persona lo emite cada sitio de SharePoint por su cuenta: la misma
-- persona es la 473 en el sitio de anticipos y la 38 en el de cuentas bancarias. La tabla
-- tenia el correo como clave unica, asi que al sincronizar los dos sitios el segundo pisaba
-- al primero y quedaba guardado un numero de la numeracion equivocada.
--
-- El sintoma no era un error, sino un dato incorrecto: al registrar un anticipo, la columna
-- Asignado_a recibia un id valido que en la lista de anticipos designa a OTRA persona. Diez
-- pares de personas distintas compartian numero en esta tabla, lo que es imposible dentro de
-- un mismo sitio y prueba que se estaban mezclando dos numeraciones.

-- Se vacia en lugar de intentar adivinar el sitio de cada fila. Es una cache: la reconstruye
-- POST /api/v1/admin/sincronizacion/usuarios, y mientras tanto cada correo se resuelve al
-- vuelo con ensureuser, que siempre consulta el sitio de anticipos y por tanto acierta.
DELETE FROM sp_user;

ALTER TABLE sp_user ADD COLUMN sitio TEXT NOT NULL DEFAULT 'ANTICIPOS';
ALTER TABLE sp_user DROP CONSTRAINT sp_user_pkey;
ALTER TABLE sp_user ADD PRIMARY KEY (sitio, email);

-- Sin valor por defecto: quien inserte una fila debe decir de que sitio salio el numero.
ALTER TABLE sp_user ALTER COLUMN sitio DROP DEFAULT;

ALTER TABLE sp_user ADD CONSTRAINT sp_user_sitio_valido
    CHECK (sitio IN ('ANTICIPOS', 'CUENTAS'));

-- No se pone un indice unico sobre (sitio, lookup_id) aunque delataria el error original:
-- una misma persona puede tener varias direcciones que ensureuser resuelve al mismo numero
-- (cesar.valencia@dpworld.com y cvalencia@pe.dpworld.com son ambas el 567), y esa repeticion
-- es legitima. La deteccion queda como consulta de diagnostico, no como restriccion.
CREATE INDEX sp_user_sitio_lookup_id ON sp_user (sitio, lookup_id);
