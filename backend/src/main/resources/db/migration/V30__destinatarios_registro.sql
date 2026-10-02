-- Destinatarios del correo de registro, configurables (02/10/2026). Ver
-- docs/specs/destinatarios-registro.md.
--
-- Hasta ahora estaban en application.yml (paycontrol.correo.casillas, defecto, paita). Ahora se
-- configuran desde la aplicacion: el administrador general la lista de cada area general, y el de
-- area los adicionales de su area especifica. Quien registra, el ejecutivo y la agencia siguen
-- yendo siempre en «Para»; esto solo anade.

CREATE TABLE correo_destinatario (
    id                  BIGSERIAL PRIMARY KEY,
    area_general_clave  TEXT NOT NULL REFERENCES area_general (clave),
    -- Nulo: de toda el area general (lo edita el administrador general). Con valor: adicional de esa
    -- area especifica (lo edita tambien su administrador de area).
    area_id             BIGINT REFERENCES area (id),
    -- Nulo: cualquier sede. Con valor (CLL, PAI): solo si el anticipo es de esa sede.
    sede                TEXT,
    campo               TEXT NOT NULL CHECK (campo IN ('PARA', 'CC')),
    email               TEXT NOT NULL CHECK (email = lower(trim(email)) AND email LIKE '%_@_%'),
    nombre              TEXT,
    -- USUARIO: una persona. LISTA: lista de distribucion o grupo con correo (las casillas dpwl.*).
    tipo                TEXT NOT NULL CHECK (tipo IN ('USUARIO', 'LISTA')),
    -- Ultima comprobacion contra el directorio. Nulo: nunca comprobado.
    en_directorio       BOOLEAN,
    comprobado_en       TIMESTAMPTZ,
    activo              BOOLEAN NOT NULL DEFAULT TRUE,
    creado_por          TEXT NOT NULL,
    creado_en           TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    quitado_por         TEXT,
    quitado_en          TIMESTAMPTZ
);

-- La misma direccion no puede estar dos veces en el mismo sitio (ni en Para y CC a la vez).
CREATE UNIQUE INDEX ux_correo_destinatario_activo ON correo_destinatario
    (area_general_clave, coalesce(area_id, 0), coalesce(sede, ''), email) WHERE activo;

CREATE TABLE correo_registro_config (
    clave            TEXT PRIMARY KEY,
    valor            TEXT NOT NULL,
    actualizado_por  TEXT,
    actualizado_en   TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

-- ACTIVO: los correos salen como hasta ahora. PRUEBA: solo al buzon que envia, con una franja que
-- dice a quien le habria llegado. Arranca ACTIVO para no cambiar nada el dia del despliegue.
INSERT INTO correo_registro_config (clave, valor, actualizado_por) VALUES ('modo', 'ACTIVO', 'migracion');

-- Lo que habia en application.yml el 02/10/2026, en CC. Tipo y nombre comprobados ese dia contra el
-- directorio: las dpwl.* son listas de distribucion y sandro.solorzano ya no existe.
INSERT INTO correo_destinatario (area_general_clave, sede, campo, email, nombre, tipo, en_directorio, comprobado_en, creado_por)
SELECT a, s, 'CC', e, n, t, d, NOW(), 'migracion' FROM (VALUES
    ('SERVICIOS_LOGISTICOS_INTEGRALES', NULL, 'dpwl.gestiondevb@dpworld.com', 'DPWL Gestion de VB', 'LISTA', TRUE),
    ('SERVICIOS_LOGISTICOS_INTEGRALES', NULL, 'dpwl.slianalisis@dpworld.com', 'DPWL SLI Analisis', 'LISTA', TRUE),
    ('SERVICIOS_LOGISTICOS_INTEGRALES', NULL, 'mvilca@pe.dpworld.com', 'Maria Vilca', 'USUARIO', TRUE),
    ('COSTOS', NULL, 'dpwl.gestiondevb@dpworld.com', 'DPWL Gestion de VB', 'LISTA', TRUE),
    ('COSTOS', NULL, 'dpwl.slianalisis@dpworld.com', 'DPWL SLI Analisis', 'LISTA', TRUE),
    ('COSTOS', NULL, 'mvilca@pe.dpworld.com', 'Maria Vilca', 'USUARIO', TRUE),
    ('COSTOS', NULL, 'dpwl.controlcostos@dpworld.com', 'DPWL Control de Costos', 'LISTA', TRUE),
    ('COSTOS', 'PAI', 'dpwl.costospaita@dpworld.com', 'DPWL Costos Paita', 'LISTA', TRUE),
    ('FFWW', NULL, 'dpwl.opsairff@dpworld.com', 'DPWL Ops Air', 'LISTA', TRUE),
    ('FFWW', NULL, 'dpwl.opsoceanff@dpworld.com', 'DPWL Ops Ocean', 'LISTA', TRUE),
    ('ATENCION_AL_CLIENTE', NULL, 'luis.pereze@dpworld.com', 'Luis Perez Echavarria', 'USUARIO', TRUE),
    ('ATENCION_AL_CLIENTE', NULL, 'eduardo.zapata@dpworld.com', 'Eduardo Zapata', 'USUARIO', TRUE),
    ('ATENCION_AL_CLIENTE', NULL, 'sandro.solorzano@dpworld.com', NULL, 'USUARIO', FALSE),
    ('COMPRAS', NULL, 'dpwl.gestiondevb@dpworld.com', 'DPWL Gestion de VB', 'LISTA', TRUE),
    ('COMPRAS', NULL, 'dpwl.slianalisis@dpworld.com', 'DPWL SLI Analisis', 'LISTA', TRUE),
    ('COMPRAS', NULL, 'mvilca@pe.dpworld.com', 'Maria Vilca', 'USUARIO', TRUE),
    ('TRANSPORTE', NULL, 'dpwl.gestiondevb@dpworld.com', 'DPWL Gestion de VB', 'LISTA', TRUE),
    ('TRANSPORTE', NULL, 'dpwl.slianalisis@dpworld.com', 'DPWL SLI Analisis', 'LISTA', TRUE),
    ('TRANSPORTE', NULL, 'mvilca@pe.dpworld.com', 'Maria Vilca', 'USUARIO', TRUE)
) AS v (a, s, e, n, t, d)
-- Por si un entorno no tuviera alguna de las areas (las pruebas parten de una base vacia).
WHERE EXISTS (SELECT 1 FROM area_general g WHERE g.clave = v.a);
