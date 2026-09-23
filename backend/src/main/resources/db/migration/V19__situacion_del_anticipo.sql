-- Situacion de cada anticipo en el camino aprobacion -> pago -> rendicion -> cierre.
--
-- Hasta ahora bloqueo, tablero e historial contaban cada uno a su manera, y el tablero miraba la
-- bandera factura_subida: 365 anticipos «Rendido a contabilidad» la tienen en false porque su
-- factura se gestiono fuera de la aplicacion, y aparecian como deuda (el caso de Pedro Zumaran,
-- 22/09/2026). La regla vive ahora en un solo sitio, esta vista, y todos la leen de aqui.
--
-- Reglas acordadas el 23/09/2026 (docs/specs/observaciones-22-09.md, fase 2):
--
--   Enviado a contabilidad  Status_aprob = Approved y pdf_generado
--   Prueba de pago          constancia_enviada, o una constancia adjunta, o una confirmacion
--                           (del ejecutivo, de un administrador, o supuesta tras 5 dias)
--
--   ANULADO                 Estado = Anulado
--   CERRADO                 Estado = Rendido a contabilidad o Aplicado
--   EN_VALIDACION           Estado = Enviado a costos: ya rindio, falta que se cierre
--   PENDIENTE_FACTURA       Estado = En revision (devuelto a quien rinde), o
--                           enviado a contabilidad, con prueba de pago y sin rendir
--   PAGO_POR_CONFIRMAR      enviado a contabilidad sin ninguna prueba de pago
--   EN_APROBACION           todavia no aprobado o no enviado a contabilidad
--
-- Solo PENDIENTE_FACTURA bloquea. «Pendiente por cerrar» es PENDIENTE_FACTURA + EN_VALIDACION.

CREATE TABLE confirmacion_pago (
    anticipo_sp_id  BIGINT PRIMARY KEY,
    -- CONFIRMADO: lo dijo una persona. SUPUESTO: nadie respondio en el plazo y se da por pagado.
    tipo            TEXT NOT NULL CHECK (tipo IN ('CONFIRMADO', 'SUPUESTO')),
    confirmado_por  TEXT,
    confirmado_en   TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    nota            TEXT,
    CONSTRAINT confirmado_tiene_autor CHECK (tipo = 'SUPUESTO' OR confirmado_por IS NOT NULL)
);

COMMENT ON TABLE confirmacion_pago IS
    'Prueba de pago cuando SharePoint no la tiene (constancia_enviada = false y sin constancia '
    'adjunta). Una fila basta para que el anticipo cuente como pagado.';

CREATE VIEW v_situacion_anticipo AS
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
       END AS situacion
FROM anticipo a
CROSS JOIN LATERAL (
    SELECT (a.status_aprob = 'Approved' AND COALESCE(a.pdf_generado, FALSE)) AS enviado_contabilidad
) e
CROSS JOIN LATERAL (
    SELECT (COALESCE(a.constancia_enviada, FALSE)
            OR EXISTS (SELECT 1 FROM documento d
                       WHERE d.anticipo_sp_id = a.sp_id AND d.tipo = 'CONSTANCIA' AND d.activo)
            OR EXISTS (SELECT 1 FROM confirmacion_pago c WHERE c.anticipo_sp_id = a.sp_id)
           ) AS prueba_de_pago
) p;

COMMENT ON VIEW v_situacion_anticipo IS
    'Unica definicion de la situacion de un anticipo. Bloqueo, tablero e historial la leen de aqui.';
