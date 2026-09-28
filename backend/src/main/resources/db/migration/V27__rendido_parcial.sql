-- Rendido parcial (fase 6, docs/specs/rendido-parcial.md, 27/09/2026).
--
-- Un anticipo rendido con facturas por menos de su importe se parte: el original se queda con lo
-- rendido (importe facturado, codigo con -1) y el saldo pasa a un elemento nuevo de SharePoint,
-- copia del original con otro codigo e importe. Aqui queda la trazabilidad de cada particion y de
-- cada saldo cerrado sin factura, que en SharePoint queda como «Aplicado».

CREATE TABLE particion (
    id                      BIGSERIAL PRIMARY KEY,
    -- Codigo del anticipo tal como se registro, sin sufijos: agrupa todas sus partes.
    raiz_codigo             TEXT NOT NULL,
    original_sp_id          BIGINT NOT NULL,
    saldo_sp_id             BIGINT,
    importe_antes           NUMERIC(14, 2) NOT NULL,
    importe_rendido         NUMERIC(14, 2) NOT NULL,
    importe_saldo           NUMERIC(14, 2) NOT NULL,
    moneda                  TEXT,
    codigo_original_antes   TEXT,
    codigo_original_despues TEXT NOT NULL,
    codigo_saldo            TEXT NOT NULL,
    -- INICIADA: nada escrito aun. SALDO_CREADO: el saldo existe en SharePoint. ORIGINAL_AJUSTADO:
    -- el original ya tiene su importe y codigo nuevos. COMPLETA: y la factura se rindio.
    estado                  TEXT NOT NULL DEFAULT 'INICIADA'
                            CHECK (estado IN ('INICIADA', 'SALDO_CREADO', 'ORIGINAL_AJUSTADO', 'COMPLETA')),
    error                   TEXT,
    creado_por              TEXT NOT NULL,
    creado_en               TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    completado_en           TIMESTAMPTZ,
    CONSTRAINT importes_cuadran CHECK (importe_rendido > 0 AND importe_saldo > 0
                                       AND importe_rendido + importe_saldo = importe_antes)
);

CREATE UNIQUE INDEX ux_particion_codigo_saldo ON particion (codigo_saldo);
CREATE UNIQUE INDEX ux_particion_saldo ON particion (saldo_sp_id) WHERE saldo_sp_id IS NOT NULL;
CREATE INDEX ix_particion_raiz ON particion (raiz_codigo);
CREATE INDEX ix_particion_original ON particion (original_sp_id);

CREATE TABLE cierre_saldo (
    id              BIGSERIAL PRIMARY KEY,
    anticipo_sp_id  BIGINT NOT NULL,
    -- DEVOLUCION: con constancia de devolucion. ADMINISTRADOR: el general o el del area, con motivo.
    -- COMENTARIO: quien rinde o Costos, con comentario y documento opcional.
    via             TEXT NOT NULL CHECK (via IN ('DEVOLUCION', 'ADMINISTRADOR', 'COMENTARIO')),
    motivo          TEXT NOT NULL CHECK (length(trim(motivo)) >= 5),
    documento_id    BIGINT,
    estado_anterior TEXT,
    cerrado_por     TEXT NOT NULL,
    cerrado_en      TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT devolucion_con_documento CHECK (via <> 'DEVOLUCION' OR documento_id IS NOT NULL)
);

CREATE INDEX ix_cierre_saldo_anticipo ON cierre_saldo (anticipo_sp_id);

-- La situacion aprende dos cosas de las particiones:
--   * un saldo esta pagado por definicion: es parte de un anticipo que se rindio, y solo se rinde
--     lo pagado. Su constancia se copia, pero el original pudo no tenerla adjunta;
--   * el plazo de gracia de un saldo se cuenta desde la particion (inicio_plazo), no desde la
--     Fecha, que es la del original porque el saldo es su copia.
CREATE OR REPLACE VIEW v_situacion_anticipo AS
SELECT a.sp_id,
       e.enviado_contabilidad,
       p.prueba_de_pago,
       CASE
           WHEN a.estado = 'Anulado' THEN 'ANULADO'
           WHEN a.estado IN ('Rendido a contabilidad', 'Aplicado') THEN 'CERRADO'
           WHEN a.estado = 'Enviado a costos' THEN 'EN_VALIDACION'
           WHEN a.estado = 'En revisión' THEN 'PENDIENTE_FACTURA'
           WHEN COALESCE(a.status_aprob, '') = 'Rejected' THEN 'RECHAZADO'
           WHEN COALESCE(a.status_aprob, '') <> 'Approved' THEN 'EN_APROBACION'
           WHEN NOT e.enviado_contabilidad THEN 'APROBADO'
           WHEN a.tipo_anticipo = 'Anticipo directo' AND COALESCE(a.factura_subida, FALSE) THEN 'EN_VALIDACION'
           WHEN p.prueba_de_pago THEN 'PENDIENTE_FACTURA'
           ELSE 'PAGO_POR_CONFIRMAR'
       END AS situacion,
       (NOT p.prueba_de_pago
        AND COALESCE(a.estado, '') NOT IN ('Anulado', 'Rendido a contabilidad', 'Aplicado')
        AND (e.enviado_contabilidad OR COALESCE(a.estado, '') IN ('En revisión', 'Enviado a costos'))
       ) AS pago_por_confirmar,
       COALESCE(pt.creado_en, a.fecha) AS inicio_plazo
FROM anticipo a
LEFT JOIN particion pt ON pt.saldo_sp_id = a.sp_id
CROSS JOIN LATERAL (
    SELECT (COALESCE(a.status_aprob, '') = 'Approved' AND COALESCE(a.pdf_generado, FALSE)) AS enviado_contabilidad
) e
CROSS JOIN LATERAL (
    SELECT (COALESCE(a.constancia_enviada, FALSE)
            OR pt.id IS NOT NULL
            OR EXISTS (SELECT 1 FROM documento d
                       WHERE d.anticipo_sp_id = a.sp_id AND d.tipo = 'CONSTANCIA' AND d.activo)
            OR EXISTS (SELECT 1 FROM confirmacion_pago c WHERE c.anticipo_sp_id = a.sp_id)
           ) AS prueba_de_pago
) p;
