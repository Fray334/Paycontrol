-- =====================================================================================
-- Datos semilla extraidos de la Power App y de los flujos de Power Automate.
-- Todo lo que antes estaba hardcodeado en formulas o en acciones de flujo vive aqui,
-- de modo que cambiar un aprobador o un concepto no exija recompilar ni republicar.
-- =====================================================================================

-- -------------------------------------------------------------------------------------
-- Areas generales (combo de la pantalla de bienvenida, Screen2)
-- 'formulario' reproduce la bifurcacion Screen3_3 (COMPLETO) / Screen3_4 (REDUCIDO).
-- -------------------------------------------------------------------------------------
INSERT INTO area_general (clave, etiqueta, requiere_subarea, formulario, orden) VALUES
    ('SERVICIOS_LOGISTICOS_INTEGRALES', 'Servicios Logísticos Integrales', TRUE,  'COMPLETO', 1),
    ('COSTOS',                          'Costos',                          FALSE, 'COMPLETO', 2),
    ('FFWW',                            'FFWW',                            TRUE,  'COMPLETO', 3),
    ('COMPRAS',                         'Compras',                         TRUE,  'REDUCIDO', 4),
    ('TRANSPORTE',                      'Transporte',                      FALSE, 'REDUCIDO', 5),
    ('ATENCION_AL_CLIENTE',             'Atención al cliente',             FALSE, 'REDUCIDO', 6);

-- -------------------------------------------------------------------------------------
-- Subareas. 'clave_aprobacion' es lo que se compara contra ejecutivo.area_clave
-- (la columna 'dry-reefer' de LISTA DE CUENTAS BANCARIAS).
-- -------------------------------------------------------------------------------------
INSERT INTO area (area_general_clave, etiqueta, clave_aprobacion, orden) VALUES
    ('SERVICIOS_LOGISTICOS_INTEGRALES', 'Dry',                'DRY',                 1),
    ('SERVICIOS_LOGISTICOS_INTEGRALES', 'Reefer',             'REEFER',              2),
    ('FFWW',                            'FFWW Pricing',       'FFWW PRICING',        1),
    ('FFWW',                            'FFWW Operaciones',   'FFWW OPERACIONES',    2),
    ('COSTOS',                          'Costos',             'COSTOS',              1),
    ('TRANSPORTE',                      'Transporte',         'TRANSPORTE',          1),
    ('ATENCION_AL_CLIENTE',             'Atención al cliente','ATENCIÓN AL CLIENTE',  1),
    ('COMPRAS',                         'RRHH',               'RRHH',                1),
    ('COMPRAS',                         'Contabilidad',       'COMPRAS',             2),
    ('COMPRAS',                         'Legal',              'COMPRAS',             3),
    ('COMPRAS',                         'Contract Logistics', 'COMPRAS',             4),
    ('COMPRAS',                         'FFWW Pricing',       'FFWW PRICING',        5),
    ('COMPRAS',                         'FFWW Operaciones',   'FFWW OPERACIONES',    6),
    ('COMPRAS',                         'Cobranzas',          'COMPRAS',             7),
    ('COMPRAS',                         'Compras',            'COMPRAS',             8),
    ('COMPRAS',                         'Transporte',         'TRANSPORTE',          9),
    ('COMPRAS',                         'Costos',             'COSTOS',             10);

-- -------------------------------------------------------------------------------------
-- Prefijos del codigo de anticipo (Switch del flujo 'Solicitud de anticipo 1.0').
-- Si el concepto no figura aqui se usan sus 2 primeras letras en mayuscula.
-- -------------------------------------------------------------------------------------
INSERT INTO concepto_inicial (concepto, iniciales) VALUES
    ('visto bueno',              'VB'),
    ('visto bueno paita',        'VBP'),
    ('sobrestadía',              'SE'),
    ('sobrestadia',              'SE'),
    ('gastos administrativos',   'GA'),
    ('gate in',                  'GI'),
    ('thc',                      'TH'),
    ('derecho de embarque',      'DE'),
    -- Presente en los datos historicos con el mismo prefijo DE.
    ('derecho de embarque o descarga', 'DE');

-- -------------------------------------------------------------------------------------
-- Conceptos por area (combos de Screen3_3 y Screen3_4)
-- -------------------------------------------------------------------------------------
INSERT INTO concepto (area_general_clave, etiqueta, iniciales, permite_texto_libre, orden) VALUES
    -- Servicios Logisticos Integrales / Costos / Compras / Transporte / Atencion al cliente
    ('SERVICIOS_LOGISTICOS_INTEGRALES', 'Visto Bueno',                    'VB',  FALSE, 1),
    ('SERVICIOS_LOGISTICOS_INTEGRALES', 'Visto bueno Paita',              'VBP', FALSE, 2),
    ('SERVICIOS_LOGISTICOS_INTEGRALES', 'Sobrestadía',                    'SE',  FALSE, 3),
    ('SERVICIOS_LOGISTICOS_INTEGRALES', 'Precinto Adicional',             NULL,  FALSE, 4),
    ('SERVICIOS_LOGISTICOS_INTEGRALES', 'Gate In',                        'GI',  FALSE, 5),
    ('SERVICIOS_LOGISTICOS_INTEGRALES', 'THC',                            'TH',  FALSE, 6),
    ('SERVICIOS_LOGISTICOS_INTEGRALES', 'Derecho de Embarque o Descarga', 'DE',  FALSE, 7),
    ('SERVICIOS_LOGISTICOS_INTEGRALES', 'Gastos Administrativos',         'GA',  FALSE, 8),
    ('SERVICIOS_LOGISTICOS_INTEGRALES', 'Otros (Ingresar Manualmente)',   NULL,  TRUE,  9),

    ('COSTOS', 'Visto Bueno',                    'VB',  FALSE, 1),
    ('COSTOS', 'Visto bueno Paita',              'VBP', FALSE, 2),
    ('COSTOS', 'Sobrestadía',                    'SE',  FALSE, 3),
    ('COSTOS', 'Precinto Adicional',             NULL,  FALSE, 4),
    ('COSTOS', 'Gate In',                        'GI',  FALSE, 5),
    ('COSTOS', 'THC',                            'TH',  FALSE, 6),
    ('COSTOS', 'Derecho de Embarque o Descarga', 'DE',  FALSE, 7),
    ('COSTOS', 'Gastos Administrativos',         'GA',  FALSE, 8),
    ('COSTOS', 'Otros (Ingresar Manualmente)',   NULL,  TRUE,  9),

    ('COMPRAS', 'Visto Bueno',                    'VB',  FALSE, 1),
    ('COMPRAS', 'Visto bueno Paita',              'VBP', FALSE, 2),
    ('COMPRAS', 'Sobrestadía',                    'SE',  FALSE, 3),
    ('COMPRAS', 'Precinto Adicional',             NULL,  FALSE, 4),
    ('COMPRAS', 'Gate In',                        'GI',  FALSE, 5),
    ('COMPRAS', 'THC',                            'TH',  FALSE, 6),
    ('COMPRAS', 'Derecho de Embarque o Descarga', 'DE',  FALSE, 7),
    ('COMPRAS', 'Gastos Administrativos',         'GA',  FALSE, 8),
    ('COMPRAS', 'Otros (Ingresar Manualmente)',   NULL,  TRUE,  9),

    ('TRANSPORTE', 'Visto Bueno',                    'VB',  FALSE, 1),
    ('TRANSPORTE', 'Visto bueno Paita',              'VBP', FALSE, 2),
    ('TRANSPORTE', 'Sobrestadía',                    'SE',  FALSE, 3),
    ('TRANSPORTE', 'Precinto Adicional',             NULL,  FALSE, 4),
    ('TRANSPORTE', 'Gate In',                        'GI',  FALSE, 5),
    ('TRANSPORTE', 'THC',                            'TH',  FALSE, 6),
    ('TRANSPORTE', 'Derecho de Embarque o Descarga', 'DE',  FALSE, 7),
    ('TRANSPORTE', 'Gastos Administrativos',         'GA',  FALSE, 8),
    ('TRANSPORTE', 'Otros (Ingresar Manualmente)',   NULL,  TRUE,  9),

    ('ATENCION_AL_CLIENTE', 'Visto Bueno',                    'VB',  FALSE, 1),
    ('ATENCION_AL_CLIENTE', 'Visto bueno Paita',              'VBP', FALSE, 2),
    ('ATENCION_AL_CLIENTE', 'Sobrestadía',                    'SE',  FALSE, 3),
    ('ATENCION_AL_CLIENTE', 'Precinto Adicional',             NULL,  FALSE, 4),
    ('ATENCION_AL_CLIENTE', 'Gate In',                        'GI',  FALSE, 5),
    ('ATENCION_AL_CLIENTE', 'THC',                            'TH',  FALSE, 6),
    ('ATENCION_AL_CLIENTE', 'Derecho de Embarque o Descarga', 'DE',  FALSE, 7),
    ('ATENCION_AL_CLIENTE', 'Gastos Administrativos',         'GA',  FALSE, 8),
    ('ATENCION_AL_CLIENTE', 'Otros (Ingresar Manualmente)',   NULL,  TRUE,  9),

    -- FFWW usa su propio catalogo de conceptos.
    ('FFWW', 'Visto Bueno',                    'VB',  FALSE,  1),
    ('FFWW', 'Flete',                          NULL,  FALSE,  2),
    ('FFWW', 'Emisión de BL',                  NULL,  FALSE,  3),
    ('FFWW', 'EMISION DE BL Y VISTO BUENO',    NULL,  FALSE,  4),
    ('FFWW', 'Telex Release',                  NULL,  FALSE,  5),
    ('FFWW', 'Gastos relacionados al flete',   NULL,  FALSE,  6),
    ('FFWW', 'Rebate/Reembolso',               NULL,  FALSE,  7),
    ('FFWW', 'Handling',                       NULL,  FALSE,  8),
    ('FFWW', 'Sobrestadía',                    'SE',  FALSE,  9),
    ('FFWW', 'Gastos Operativos',              NULL,  FALSE, 10),
    ('FFWW', 'Corrección de BL',               NULL,  FALSE, 11),
    ('FFWW', 'Profit Share',                   NULL,  FALSE, 12),
    ('FFWW', 'Recargo',                        NULL,  FALSE, 13),
    ('FFWW', 'Otros (Ingresar Manualmente)',   NULL,  TRUE,  14);

-- -------------------------------------------------------------------------------------
-- Aprobadores por area, tomados del flujo 'Actualizar_aprobadores' (el que invoca la
-- solicitud individual). El ejecutivo del solicitante se antepone en tiempo de ejecucion
-- y es quien queda en 'Asignado_a'.
--
-- NOTA: el flujo 'enviar_aprobar_masivo' define DRY como fcisneros + jretuerto, mientras
-- que 'Actualizar_aprobadores' define DRY como fcisneros + cvalencia. Se toma el segundo
-- por ser el que aplica a la solicitud individual; conviene confirmarlo con negocio.
--
-- Ambos flujos bifurcan por importe < 10000 pero asignan la misma lista en las dos ramas,
-- de modo que el umbral quedo sin efecto. Aqui se modela con importe_min/importe_max para
-- poder activarlo sin cambiar codigo.
-- -------------------------------------------------------------------------------------
INSERT INTO aprobador_regla (area_clave, importe_min, importe_max, email, orden) VALUES
    ('DRY',                 0, NULL, 'fcisneros@pe.dpworld.com',        1),
    ('DRY',                 0, NULL, 'cvalencia@pe.dpworld.com',        2),

    ('REEFER',              0, NULL, 'mampuero@pe.dpworld.com',         1),
    ('REEFER',              0, NULL, 'cvalencia@pe.dpworld.com',        2),

    ('COSTOS',              0, NULL, 'caparicio@pe.dpworld.com',        1),
    ('COSTOS',              0, NULL, 'cvalencia@pe.dpworld.com',        2),

    ('TRANSPORTE',          0, NULL, 'salvarez@pe.dpworld.com',         1),
    ('TRANSPORTE',          0, NULL, 'cvalencia@pe.dpworld.com',        2),

    ('COMPRAS',             0, NULL, 'mampuero@pe.dpworld.com',         1),
    ('COMPRAS',             0, NULL, 'jretuerto@pe.dpworld.com',        2),
    ('COMPRAS',             0, NULL, 'dmelendez@pe.dpworld.com',        3),
    ('COMPRAS',             0, NULL, 'cortizdezevallos@pe.dpworld.com', 4),

    ('FFWW OPERACIONES',    0, NULL, 'jseminario@pe.dpworld.com',       1),
    ('FFWW OPERACIONES',    0, NULL, 'psaavedra@pe.dpworld.com',        2),

    ('FFWW PRICING',        0, NULL, 'srojas@pe.dpworld.com',           1),
    ('FFWW PRICING',        0, NULL, 'psaavedra@pe.dpworld.com',        2),

    ('ATENCIÓN AL CLIENTE', 0, NULL, 'ezapatas@pe.dpworld.com',         1),
    ('ATENCIÓN AL CLIENTE', 0, NULL, 'ssolorzano@pe.dpworld.com',       2),

    ('RRHH',                0, NULL, 'mampuero@pe.dpworld.com',         1),
    ('RRHH',                0, NULL, 'jretuerto@pe.dpworld.com',        2);

-- Correlativo FFWW. En SharePoint vive en LISTA DE CUENTAS BANCARIAS, item 1, columna
-- 'Ruc_cliente'. Se replica aqui para poder serializar la asignacion sin condiciones de
-- carrera; el valor real se sincroniza al arrancar.
INSERT INTO secuencia (clave, valor) VALUES ('FFWW_PC', 0);

INSERT INTO sync_state (clave) VALUES ('ANTICIPOS'), ('CUENTAS');
