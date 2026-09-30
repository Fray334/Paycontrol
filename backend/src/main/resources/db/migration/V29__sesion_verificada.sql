-- Sesion verificada por Turnstile (30/09/2026). Ver docs/specs/captcha-acceso.md.
--
-- El acceso va del navegador a Firebase sin pasar por aqui, asi que un captcha en la pantalla no
-- frena a quien llame a Firebase directamente. Lo que si se puede es no servir datos a una sesion
-- que no paso el captcha: cada sesion (usuario + instante del inicio de sesion, que no cambia al
-- renovar el token) se verifica una vez y queda anotada.

CREATE TABLE sesion_verificada (
    uid            TEXT NOT NULL,
    auth_time      BIGINT NOT NULL,
    email          TEXT NOT NULL,
    ip             TEXT,
    verificada_en  TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    PRIMARY KEY (uid, auth_time)
);

-- Para borrar las viejas: Firebase mantiene una sesion abierta indefinidamente, pero se renueva al
-- volver a entrar; 90 dias sin volver a entrar obliga a una verificacion invisible mas, nada grave.
CREATE INDEX ix_sesion_verificada_fecha ON sesion_verificada (verificada_en);
