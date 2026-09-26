-- Un anticipo solo cuenta como pagado con una prueba de verdad (decision del 25/09/2026).
--
-- V19 admitia dos pruebas mas que resultaron no serlo:
--
--   * La SUPUESTA: nadie respondio en 5 dias y se daba por pagado. El silencio del ejecutivo no
--     dice nada del pago.
--   * Rendir la factura: se anotaba como confirmacion. Tampoco: hay anticipos que se pagan despues
--     de enviar la factura (los «anticipos directos»). Hoy son contados y PayControl aun no los
--     trata, pero lo hara, y la regla no puede darlos por pagados.
--
-- Quedan tres pruebas: constancia_enviada, una constancia adjunta, o que lo confirme una persona
-- (el ejecutivo, quien lo registro o un administrador). Nada se deduce.
--
-- Se puede rendir con el pago sin confirmar; la pregunta sigue abierta hasta que alguien responda.
-- Tampoco «En revision» prueba el pago: devuelto sin prueba, pasa a PAGO_POR_CONFIRMAR y no bloquea.
--
-- Hasta hoy no se habia anotado ninguna confirmacion (los avisos no salieron de PRUEBA), asi que
-- no hay filas que convertir.

DELETE FROM confirmacion_pago WHERE tipo = 'SUPUESTO';

ALTER TABLE confirmacion_pago DROP CONSTRAINT confirmado_tiene_autor;
ALTER TABLE confirmacion_pago DROP CONSTRAINT confirmacion_pago_tipo_check;
ALTER TABLE confirmacion_pago ADD CONSTRAINT confirmacion_pago_tipo_check CHECK (tipo = 'CONFIRMADO');
ALTER TABLE confirmacion_pago ALTER COLUMN confirmado_por SET NOT NULL;

COMMENT ON TABLE confirmacion_pago IS
    'Pago confirmado por una persona cuando SharePoint no tiene prueba (constancia_enviada = false '
    'y sin constancia adjunta). Nunca se deduce: ni del silencio ni de haber rendido.';

COMMENT ON TABLE pregunta_pago IS
    'Cuando y cuantas veces se pregunto si un anticipo se pago. Solo informa: no hay plazo tras el '
    'que se de por pagado.';

-- pago_por_confirmar: aprobado y enviado a contabilidad, sin prueba de pago y sin cerrar. Es mas
-- amplio que la situacion PAGO_POR_CONFIRMAR: incluye lo ya rendido (EN_VALIDACION) sin prueba,
-- que tambien se puede confirmar.
CREATE OR REPLACE VIEW v_situacion_anticipo AS
SELECT a.sp_id,
       e.enviado_contabilidad,
       p.prueba_de_pago,
       CASE
           WHEN a.estado = 'Anulado' THEN 'ANULADO'
           WHEN a.estado IN ('Rendido a contabilidad', 'Aplicado') THEN 'CERRADO'
           WHEN a.estado = 'Enviado a costos' THEN 'EN_VALIDACION'
           WHEN a.estado = 'En revisión' AND p.prueba_de_pago THEN 'PENDIENTE_FACTURA'
           WHEN a.estado = 'En revisión' THEN 'PAGO_POR_CONFIRMAR'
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
