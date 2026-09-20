-- Control de la migracion de anticipos rendidos a Historico_Anticipos
-- (docs/specs/migracion-historico.md, seccion 7.6).
--
-- migracion_item es la segunda barrera contra duplicados: su clave es el ID de origen, asi que
-- un elemento no puede figurar dos veces. La primera barrera es la columna ID_Origen de la lista
-- historica, con valores unicos. Refleja lo que ya ocurrio en SharePoint, nunca lo anticipa.

CREATE TABLE migracion_lote (
    id              BIGSERIAL PRIMARY KEY,
    tipo            TEXT NOT NULL CHECK (tipo IN ('SIMULACION', 'PILOTO', 'COMPLETA', 'REINTENTO', 'NOCTURNA', 'RETIRO')),
    iniciado_por    TEXT NOT NULL,
    estado          TEXT NOT NULL DEFAULT 'EN_CURSO'
                    CHECK (estado IN ('EN_CURSO', 'TERMINADO', 'DETENIDO', 'FALLIDO')),
    inicio          TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    fin             TIMESTAMPTZ,
    parametros      JSONB,
    contadores      JSONB,
    mensaje         TEXT
);

CREATE TABLE migracion_item (
    origen_sp_id        BIGINT PRIMARY KEY,
    historico_sp_id     BIGINT UNIQUE,
    estado              TEXT NOT NULL,
    codigo_anticipo     TEXT,
    ultimo_lote_id      BIGINT REFERENCES migracion_lote (id),
    versiones_origen    INTEGER,
    versiones_copiadas  INTEGER NOT NULL DEFAULT 0,
    adjuntos_origen     INTEGER,
    adjuntos_copiados   INTEGER NOT NULL DEFAULT 0,
    campos_no_migrados  JSONB,
    adjuntos_con_error  JSONB,
    incidencias         JSONB,
    intentos            INTEGER NOT NULL DEFAULT 0,
    ultimo_error        TEXT,
    -- Modified del origen al copiarlo: si luego cambia, hay desfase (RF-13).
    origen_modificado   TIMESTAMPTZ,
    creado_en           TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    actualizado_en      TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    completado_en       TIMESTAMPTZ,
    retirado_en         TIMESTAMPTZ
);
CREATE INDEX idx_migracion_item_estado ON migracion_item (estado);

-- El reporte: una fila por elemento procesado en cada lote, con lo que paso.
CREATE TABLE migracion_evento (
    id              BIGSERIAL PRIMARY KEY,
    lote_id         BIGINT NOT NULL REFERENCES migracion_lote (id),
    origen_sp_id    BIGINT NOT NULL,
    resultado       TEXT NOT NULL,
    detalle         JSONB,
    creado_en       TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
CREATE INDEX idx_migracion_evento_lote ON migracion_evento (lote_id);

-- Fase 5: un anticipo retirado de la lista de trabajo se archiva en el espejo, no se borra.
ALTER TABLE anticipo ADD COLUMN historico_sp_id BIGINT;
ALTER TABLE anticipo ADD COLUMN archivado_en TIMESTAMPTZ;
