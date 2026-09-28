-- Autorregistro con lista blanca (F6, 28/09/2026). Ver docs/specs/acceso-lista-blanca.md.
--
-- Sustituye el filtro por dominio: las agencias de aduana entran con correos de cualquier
-- proveedor, asi que lo que autoriza es el correo, no su dominio. Se comprueba en cada peticion.

CREATE TABLE acceso_autorizado (
    email          TEXT PRIMARY KEY CHECK (email = lower(trim(email)) AND email LIKE '%_@_%'),
    tipo           TEXT NOT NULL CHECK (tipo IN ('INTERNO', 'AGENCIA')),
    -- Nombre de la agencia. Obligatorio en una agencia: en el panel es lo que dice quien es.
    organizacion   TEXT,
    -- AUTOMATICO: lo anadio la sincronizacion (registro anticipos, es ejecutivo o tiene un rol).
    -- MANUAL: lo anadio un administrador.
    origen         TEXT NOT NULL CHECK (origen IN ('AUTOMATICO', 'MANUAL')),
    activo         BOOLEAN NOT NULL DEFAULT TRUE,
    nota           TEXT,
    creado_por     TEXT NOT NULL,
    creado_en      TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    -- Ultima desactivacion o reactivacion. Una fila automatica desactivada no se reanade: la
    -- insercion automatica no toca filas existentes.
    cambiado_por   TEXT,
    cambiado_en    TIMESTAMPTZ,
    motivo_cambio  TEXT,
    CONSTRAINT agencia_con_nombre CHECK (tipo <> 'AGENCIA' OR length(trim(coalesce(organizacion, ''))) > 0)
);

-- Cada vez que alguien pide un enlace, autorizado o no. Sirve para el limite por correo, para
-- los intentos no autorizados del panel y como rastro: nunca se borra.
CREATE TABLE acceso_solicitud (
    id             BIGSERIAL PRIMARY KEY,
    email          TEXT NOT NULL,
    ip             TEXT,
    -- ENVIADO, NO_AUTORIZADO, LIMITE (demasiados enlaces), FALLO (no se pudo crear o enviar),
    -- PENDIENTE mientras se procesa. Quien lo pidio: el propio usuario o un administrador.
    resultado      TEXT NOT NULL CHECK (resultado IN ('PENDIENTE', 'ENVIADO', 'NO_AUTORIZADO', 'LIMITE', 'FALLO')),
    cuenta_nueva   BOOLEAN,
    pedido_por     TEXT,
    detalle        TEXT,
    creado_en      TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX ix_acceso_solicitud_email ON acceso_solicitud (email, creado_en DESC);
CREATE INDEX ix_acceso_solicitud_resultado ON acceso_solicitud (resultado, creado_en DESC);
