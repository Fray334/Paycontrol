-- Avisos de pendientes por rendir y pregunta de pago (docs/specs/observaciones-22-09.md, fase 3).
--
-- Decisiones del 23/09/2026: resumen semanal los lunes, recordatorio a 3 dias del fin de la
-- gracia y otro el dia que vence; y antes de escribir a nadie, una prueba que solo llega al
-- administrador general.

-- Modo de envio. Vive en la base y no en el .env para poder activarlo desde el panel, con su
-- autor y su fecha, sin reiniciar nada.
--   PRUEBA   nada sale hacia los destinatarios reales; la prueba manual va al administrador
--   ACTIVO   los envios programados salen a quien corresponde
--   APAGADO  no se envia nada
CREATE TABLE aviso_config (
    clave            TEXT PRIMARY KEY,
    valor            TEXT NOT NULL,
    actualizado_por  TEXT,
    actualizado_en   TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

INSERT INTO aviso_config (clave, valor, actualizado_por) VALUES ('modo', 'PRUEBA', 'sistema');

-- Cuando se pregunto por primera vez si un anticipo se pago. Pasados 5 dias sin respuesta se da
-- por pagado (confirmacion_pago con tipo SUPUESTO). Solo se anota en modo ACTIVO: si la prueba
-- arrancara el reloj, 217 anticipos se darian por pagados sin haber preguntado a nadie de verdad.
CREATE TABLE pregunta_pago (
    anticipo_sp_id  BIGINT PRIMARY KEY,
    preguntado_en   TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    ultima_vez      TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    veces           INTEGER NOT NULL DEFAULT 1
);

-- Lo enviado, para no repetir: un recordatorio por anticipo y persona, un resumen por semana.
CREATE TABLE aviso_enviado (
    id             BIGSERIAL PRIMARY KEY,
    destinatario   TEXT NOT NULL,
    tipo           TEXT NOT NULL CHECK (tipo IN ('RESUMEN', 'RESUMEN_ADMIN', 'POR_VENCER', 'VENCE_HOY')),
    -- Semana ISO para los resumenes (2026-W39), id del anticipo para los recordatorios.
    clave          TEXT NOT NULL,
    modo           TEXT NOT NULL CHECK (modo IN ('PRUEBA', 'ACTIVO')),
    anticipos      INTEGER NOT NULL DEFAULT 0,
    enviado_en     TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    UNIQUE (destinatario, tipo, clave, modo)
);

CREATE INDEX aviso_enviado_reciente ON aviso_enviado (enviado_en DESC);
