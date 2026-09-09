-- Flujo documental entre areas: Costos, Mesa de Partes y Contabilidad.
--
-- SharePoint solo conoce los dos extremos del recorrido ("Enviado a costos" y "Rendido a
-- contabilidad") mas "En revision" para las observaciones. Todo lo que ocurre entre medias vive
-- aqui, y por una razon de fondo: la columna Estado de SharePoint es un campo compartido, con
-- lista de opciones fija, que cualquiera puede editar desde la lista y que NO TIENE DONDE
-- GUARDAR EL PORQUE. Una devolucion sin motivo, sin autor y sin fecha no sirve para gestion
-- documental.
--
-- El reparto queda asi:
--
--   EN_COSTOS                    -> SharePoint: "Enviado a costos"
--   OBSERVADO_POR_COSTOS         -> SharePoint: "En revision"
--   EN_MESA_PARTES               -> solo aqui
--   OBSERVADO_POR_MESA           -> solo aqui
--   EN_CONTABILIDAD              -> solo aqui
--   OBSERVADO_POR_CONTABILIDAD   -> solo aqui
--   CERRADO                      -> SharePoint: "Rendido a contabilidad"

CREATE TABLE expediente (
    anticipo_sp_id BIGINT PRIMARY KEY,
    estado         TEXT NOT NULL,
    -- Denormalizado desde el anticipo para poder filtrar las bandejas sin unir cada vez.
    area_general   TEXT,
    creado_en      TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    actualizado_en TIMESTAMPTZ NOT NULL DEFAULT NOW(),

    CONSTRAINT expediente_estado_valido CHECK (estado IN (
        'EN_COSTOS', 'OBSERVADO_POR_COSTOS',
        'EN_MESA_PARTES', 'OBSERVADO_POR_MESA',
        'EN_CONTABILIDAD', 'OBSERVADO_POR_CONTABILIDAD',
        'CERRADO'))
);

CREATE INDEX expediente_por_estado ON expediente (estado, area_general);

-- Historial de solo-anadir: es el registro que da valor al modulo.
--
-- No se actualiza ni se borra nunca. Que una observacion siga visible despues de subsanarla es
-- justamente lo que permite reconstruir por que un anticipo tardo tres semanas.
CREATE TABLE expediente_evento (
    id             BIGSERIAL PRIMARY KEY,
    anticipo_sp_id BIGINT NOT NULL,
    tipo           TEXT NOT NULL,
    estado_anterior TEXT,
    estado_nuevo   TEXT NOT NULL,
    actor_email    TEXT NOT NULL,
    actor_rol      TEXT NOT NULL,
    comentario     TEXT,
    creado_en      TIMESTAMPTZ NOT NULL DEFAULT NOW(),

    CONSTRAINT evento_tipo_valido CHECK (tipo IN (
        'ENVIO', 'OBSERVACION', 'SUBSANACION', 'VISTO_BUENO', 'DEVOLUCION', 'CIERRE'))
);

CREATE INDEX evento_por_anticipo ON expediente_evento (anticipo_sp_id, creado_en);

-- Roles del flujo. El rol de administrador general NO se concede aqui: sigue viniendo de
-- ADMIN_EMAILS y de admin_general, y ya implica acceso a todas las bandejas.
CREATE TABLE usuario_rol (
    id         BIGSERIAL PRIMARY KEY,
    email      TEXT NOT NULL,
    rol        TEXT NOT NULL,
    activo     BOOLEAN NOT NULL DEFAULT TRUE,
    creado_en  TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    creado_por TEXT,

    CONSTRAINT usuario_rol_valido CHECK (rol IN ('COSTOS', 'MESA_PARTES', 'CONTABILIDAD')),
    CONSTRAINT usuario_rol_email_minusculas CHECK (email = LOWER(email))
);

CREATE UNIQUE INDEX usuario_rol_unico ON usuario_rol (email, rol);

-- Alcance por rol: que areas generales ve cada bandeja.
--
-- Sin filas para un rol, ese rol ve todo. Costos si tiene limite, asi que se siembra; Mesa de
-- Partes y Contabilidad son transversales y se quedan sin filas a proposito.
CREATE TABLE rol_alcance (
    rol          TEXT NOT NULL,
    area_general TEXT NOT NULL,
    PRIMARY KEY (rol, area_general),
    CONSTRAINT rol_alcance_valido CHECK (rol IN ('COSTOS', 'MESA_PARTES', 'CONTABILIDAD'))
);

INSERT INTO rol_alcance (rol, area_general) VALUES
    ('COSTOS', 'Costos'),
    ('COSTOS', 'Servicios Logísticos Integrales');

-- Los anticipos que ya tienen factura estan, por definicion, enviados a costos. Se les abre
-- expediente para que el modulo no arranque vacio ignorando lo ya rendido.
INSERT INTO expediente (anticipo_sp_id, estado, area_general)
SELECT sp_id,
       CASE WHEN estado = 'Rendido a contabilidad' THEN 'CERRADO' ELSE 'EN_COSTOS' END,
       area_general
FROM anticipo
WHERE factura_subida = TRUE;
