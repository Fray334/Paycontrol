-- «En revision» vuelve a ser pendiente de factura siempre, con o sin prueba de pago (25/09/2026).
--
-- V22 lo hacia depender de la prueba de pago y, sin ella, lo pasaba a PAGO_POR_CONFIRMAR, que no
-- bloquea. Era un error: un anticipo en revision ya se rindio, paso por Costos, Mesa de partes o
-- Contabilidad y se devolvio; corregirlo es un pendiente de quien rinde, y lo es se haya probado
-- el pago o no. Que no conste el pago no quita la deuda de subsanar lo devuelto.
--
-- El pago sigue sin deducirse: si no hay prueba, pago_por_confirmar sigue en true y se puede
-- confirmar desde Historial, pero la situacion es PENDIENTE_FACTURA y cuenta para el bloqueo.

CREATE OR REPLACE VIEW v_situacion_anticipo AS
SELECT a.sp_id,
       e.enviado_contabilidad,
       p.prueba_de_pago,
       CASE
           WHEN a.estado = 'Anulado' THEN 'ANULADO'
           WHEN a.estado IN ('Rendido a contabilidad', 'Aplicado') THEN 'CERRADO'
           WHEN a.estado = 'Enviado a costos' THEN 'EN_VALIDACION'
           WHEN a.estado = 'En revisión' THEN 'PENDIENTE_FACTURA'
           WHEN NOT e.enviado_contabilidad THEN 'EN_APROBACION'
           WHEN p.prueba_de_pago THEN 'PENDIENTE_FACTURA'
           ELSE 'PAGO_POR_CONFIRMAR'
       END AS situacion,
       (NOT p.prueba_de_pago
        AND COALESCE(a.estado, '') NOT IN ('Anulado', 'Rendido a contabilidad', 'Aplicado')
        AND (e.enviado_contabilidad OR COALESCE(a.estado, '') IN ('En revisión', 'Enviado a costos'))
       ) AS pago_por_confirmar
FROM anticipo a
CROSS JOIN LATERAL (
    SELECT (COALESCE(a.status_aprob, '') = 'Approved' AND COALESCE(a.pdf_generado, FALSE)) AS enviado_contabilidad
) e
CROSS JOIN LATERAL (
    SELECT (COALESCE(a.constancia_enviada, FALSE)
            OR EXISTS (SELECT 1 FROM documento d
                       WHERE d.anticipo_sp_id = a.sp_id AND d.tipo = 'CONSTANCIA' AND d.activo)
            OR EXISTS (SELECT 1 FROM confirmacion_pago c WHERE c.anticipo_sp_id = a.sp_id)
           ) AS prueba_de_pago
) p;
