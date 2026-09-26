-- Anticipo directo (docs/specs/anticipo-directo.md, 26/09/2026).
--
-- Un anticipo directo nace con la factura ya subida y espera «Pendiente» a que contabilidad genere
-- el PDF, momento en que pasa solo a Costos. En ese hueco no es deuda: con el PDF y una constancia
-- de pago la vista lo contaba como PENDIENTE_FACTURA, que bloquea, cuando la factura ya esta.
-- Mientras no haya PDF ya era EN_APROBACION y no cambia.
--
-- Se trata como EN_VALIDACION: la factura esta entregada y lo siguiente es de Costos. La
-- sincronizacion lo manda alli en su siguiente pasada; esto solo cubre ese intervalo, o un envio
-- que fallo y se reintentara.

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
           WHEN a.tipo_anticipo = 'Anticipo directo' AND COALESCE(a.factura_subida, FALSE) THEN 'EN_VALIDACION'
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
