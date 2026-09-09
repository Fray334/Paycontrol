-- Administradores generales gestionables desde la aplicacion.
--
-- Hasta ahora el rol venia solo de la variable de entorno ADMIN_EMAILS, lo que obligaba a
-- editar un archivo y reiniciar el servicio para dar de alta a un administrador. Esta tabla
-- lo hace operable, pero sin perder la propiedad que hacia segura la version anterior.
--
-- La clave es que ADMIN_EMAILS NO desaparece: pasa a ser el administrador de arranque, el que
-- nunca se puede revocar desde la aplicacion. Sirve para dos cosas:
--
--   1. Recuperacion. Si alguien se equivoca y revoca al ultimo administrador de esta tabla,
--      queda una via de entrada que no depende de la base de datos.
--   2. Limite al alcance de un fallo. Quien lograse escribir en esta tabla obtendria el rol,
--      pero no podria quitarselo al administrador de arranque ni impedir que este lo revierta.
--
-- Las reglas que impiden la escalada de privilegios (solo un administrador general puede
-- conceder el rol, nadie puede revocarse a si mismo, y siempre debe quedar al menos uno) van
-- en IdentidadService, no aqui: dependen de quien hace la peticion, algo que el esquema no ve.

CREATE TABLE admin_general (
    email      TEXT PRIMARY KEY,
    activo     BOOLEAN NOT NULL DEFAULT TRUE,
    creado_en  TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    creado_por TEXT NOT NULL,
    nota       TEXT,
    CONSTRAINT admin_general_email_minusculas CHECK (email = LOWER(email))
);

COMMENT ON TABLE admin_general IS
    'Administradores generales concedidos desde la aplicacion. Los de ADMIN_EMAILS mandan '
    'igualmente y no figuran aqui: son el punto de recuperacion y no se pueden revocar.';
