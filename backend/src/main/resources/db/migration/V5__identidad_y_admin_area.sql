-- Identidad de personas y administradores por area.
--
-- El problema que resuelve la primera tabla: una misma persona tiene DOS direcciones y ningun
-- sistema las relaciona.
--
--   SharePoint (columna de persona Aprobador_claims)  eduardo.ramirezq@dpworld.com
--   Login de la aplicacion (Email_usuario)            eramirezq@pe.dpworld.com
--
-- Comparar correos entre ambos mundos siempre da falso, asi que sin este puente un ejecutivo
-- no puede rendir los anticipos que se piden a su nombre ni queda bloqueado por ellos.
--
-- 'verificado' separa lo que sabemos de lo que suponemos. Solo un alias verificado concede
-- permisos sobre anticipos ajenos: derivar la direccion por patron acierta casi siempre, pero
-- 'andrea.tapia' -> 'atapia' podria ser otra persona apellidada Tapia, y equivocarse ahi
-- significa dar acceso a los anticipos de un tercero.

CREATE TABLE persona_alias (
    email_login    TEXT PRIMARY KEY,
    email_claims   TEXT NOT NULL,
    nombre         TEXT,
    origen         TEXT NOT NULL,
    verificado     BOOLEAN NOT NULL DEFAULT FALSE,
    nota           TEXT,
    actualizado_en TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT persona_alias_origen_valido
        CHECK (origen IN ('GRAPH', 'HISTORICO', 'DERIVADO', 'MANUAL')),
    CONSTRAINT persona_alias_login_minusculas CHECK (email_login = LOWER(email_login))
);

CREATE INDEX persona_alias_claims ON persona_alias (LOWER(email_claims));
CREATE INDEX persona_alias_verificado ON persona_alias (verificado) WHERE verificado;

COMMENT ON COLUMN persona_alias.origen IS
    'GRAPH: confirmado contra Entra ID. HISTORICO: la direccion derivada aparece en anticipos '
    'reales del mismo ejecutivo. DERIVADO: solo patron, sin confirmar. MANUAL: lo fijo un administrador.';

-- Administradores por area.
--
-- El administrador GENERAL sigue viniendo de la variable de entorno ADMIN_EMAILS y no de aqui,
-- a proposito: si el rol que concede todos los permisos se pudiera otorgar desde la propia
-- aplicacion, cualquiera que llegase a esa pantalla podria ampliarse los suyos. Esta tabla solo
-- delega el alcance de un area concreta.

CREATE TABLE admin_area (
    id         BIGSERIAL PRIMARY KEY,
    email      TEXT NOT NULL,
    area_clave TEXT NOT NULL,
    activo     BOOLEAN NOT NULL DEFAULT TRUE,
    creado_en  TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    creado_por TEXT,
    CONSTRAINT admin_area_email_minusculas CHECK (email = LOWER(email))
);

CREATE UNIQUE INDEX admin_area_unico ON admin_area (email, area_clave);
CREATE INDEX admin_area_por_email ON admin_area (email) WHERE activo;
