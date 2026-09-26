-- Anular y reasignar anticipos (fase 5, punto 4 de las observaciones del 22/09/2026).
--
-- Lo hacen el administrador general y el de area del anticipo; los ejecutivos no. Anular pone
-- «Anulado» en SharePoint y cierra el expediente, con 5 minutos para deshacerlo. Reasignar cambia
-- el Solicitante: traslada a otro ejecutivo la responsabilidad de rendir, y con ella las metricas
-- del tablero.
--
-- Cada operacion deja una fila aqui aunque el anticipo no tenga expediente (no se habia rendido):
-- el historial del expediente solo existe desde la rendicion, y una anulacion sin rastro seria
-- justo lo que un auditor preguntaria.

ALTER TABLE expediente_evento DROP CONSTRAINT evento_tipo_valido;
ALTER TABLE expediente_evento ADD CONSTRAINT evento_tipo_valido CHECK (tipo IN (
    'ENVIO', 'OBSERVACION', 'SUBSANACION', 'VISTO_BUENO', 'DEVOLUCION', 'CIERRE', 'REVERSION',
    'EDICION', 'RESPUESTA', 'SINCRONIZACION', 'ANULACION', 'REASIGNACION'));

CREATE TABLE anulacion (
    id                  BIGSERIAL PRIMARY KEY,
    anticipo_sp_id      BIGINT NOT NULL,
    -- Lo que habia antes, para poder deshacer: el Estado de SharePoint y el del expediente
    -- (nulo si no se habia rendido).
    estado_sp_anterior  TEXT,
    expediente_anterior TEXT,
    motivo              TEXT NOT NULL CHECK (length(trim(motivo)) >= 5),
    anulado_por         TEXT NOT NULL,
    anulado_en          TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    deshecho_por        TEXT,
    deshecho_en         TIMESTAMPTZ,
    CONSTRAINT deshacer_completo CHECK ((deshecho_por IS NULL) = (deshecho_en IS NULL))
);

CREATE INDEX ix_anulacion_anticipo ON anulacion (anticipo_sp_id, anulado_en DESC);

CREATE TABLE reasignacion (
    id                   BIGSERIAL PRIMARY KEY,
    anticipo_sp_id       BIGINT NOT NULL,
    solicitante_anterior TEXT,
    solicitante_nuevo    TEXT NOT NULL,
    motivo               TEXT NOT NULL CHECK (length(trim(motivo)) >= 5),
    reasignado_por       TEXT NOT NULL,
    reasignado_en        TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX ix_reasignacion_anticipo ON reasignacion (anticipo_sp_id, reasignado_en DESC);
