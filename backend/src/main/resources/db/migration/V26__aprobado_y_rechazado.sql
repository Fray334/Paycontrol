-- «En aprobación» se parte en tres (27/09/2026). Antes era todo lo que no estaba aún enviado a
-- contabilidad, y mezclaba tres momentos distintos:
--
--   EN_APROBACION  Status_aprob distinto de Approved y de Rejected: esperando a los aprobadores
--   APROBADO       Status_aprob = Approved pero sin pdf_generado: falta que contabilidad genere
--                  el PDF. Es el paso siguiente, secuencial al anterior
--   RECHAZADO      Status_aprob = Rejected: no se pagará. Salían como «En aprobación» (6 el
--                  27/09), como si alguien tuviera que aprobarlos todavía
--
-- Ninguno de los tres se rinde ni es deuda, igual que antes.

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
