-- =====================================================================================
-- Area de espera para los archivos de factura.
--
-- El usuario sube los PDF, el sistema los lee y concilia montos y BL. Si detecta una
-- discrepancia debe pedir confirmacion ANTES de adjuntarlos a SharePoint, porque un
-- adjunto en una lista no se puede retirar sin dejar rastro. Los archivos esperan aqui
-- mientras tanto.
--
-- Se guardan en base de datos y no en disco para que el flujo sobreviva a un reinicio y
-- funcione con varias instancias detras de un balanceador.
-- =====================================================================================

CREATE TABLE factura_staging (
    id              BIGSERIAL PRIMARY KEY,
    envio_id        BIGINT NOT NULL REFERENCES envio_factura (id) ON DELETE CASCADE,
    nombre          TEXT NOT NULL,
    content_type    TEXT,
    tamano          INTEGER NOT NULL,
    contenido       BYTEA NOT NULL,
    creado_en       TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    expira_en       TIMESTAMPTZ NOT NULL DEFAULT NOW() + INTERVAL '2 hours'
);

CREATE INDEX idx_factura_staging_envio  ON factura_staging (envio_id);
CREATE INDEX idx_factura_staging_expira ON factura_staging (expira_en);

-- Un envio abandonado no debe retener archivos indefinidamente: una tarea programada
-- elimina los caducados.
