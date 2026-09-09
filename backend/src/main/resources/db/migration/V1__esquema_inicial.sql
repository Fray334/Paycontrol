-- =====================================================================================
-- PayControl - esquema inicial
--
-- Criterio de diseno: SharePoint sigue siendo la FUENTE DE VERDAD del anticipo, porque
-- la Power App de aprobacion tambien escribe sobre esa lista. Postgres mantiene un
-- espejo completo (para busquedas, filtros y reportes rapidos) mas el estado propio que
-- SharePoint no puede representar: bloqueos, justificaciones, apelaciones y auditoria.
-- =====================================================================================

-- -------------------------------------------------------------------------------------
-- 1. Espejo de la lista 'ANTICIPOS_Pruebas power apps'
-- -------------------------------------------------------------------------------------
CREATE TABLE anticipo (
    sp_id               BIGINT PRIMARY KEY,               -- ID del elemento en SharePoint
    titulo              TEXT,
    email_usuario       TEXT,
    fecha               TIMESTAMPTZ,
    solicitante         TEXT,
    concepto            TEXT,
    razon_social        TEXT,
    ruc_beneficiario    TEXT,
    moneda              TEXT,
    importe             NUMERIC(18, 2),
    cuenta_corriente    TEXT,
    tipo_operacion      TEXT,
    referencia_bl       TEXT,                             -- columna interna 'Referencia'
    referencia_bk       TEXT,                             -- columna interna 'REFERENCIA_BK'
    cliente             TEXT,
    factura_subida      BOOLEAN NOT NULL DEFAULT FALSE,
    pdf_generado        BOOLEAN NOT NULL DEFAULT FALSE,
    constancia_enviada  BOOLEAN NOT NULL DEFAULT FALSE,
    integral            TEXT,
    codigo_anticipo     TEXT,
    n_factura           TEXT,
    estado              TEXT,
    observaciones       TEXT,
    asume_logistics     TEXT,
    tipo_anticipo       TEXT,
    status_aprob        TEXT,
    decision_tomada     INTEGER,
    area_general        TEXT,
    area                TEXT,
    email_agencia       TEXT,
    historial_aprobacion TEXT,
    adjuntos_count      INTEGER NOT NULL DEFAULT 0,
    sp_created          TIMESTAMPTZ,
    sp_modified         TIMESTAMPTZ,
    sp_etag             TEXT,
    sincronizado_en     TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    creado_en           TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    actualizado_en      TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_anticipo_email_usuario  ON anticipo (LOWER(email_usuario));
CREATE INDEX idx_anticipo_fecha          ON anticipo (fecha DESC);
CREATE INDEX idx_anticipo_estado         ON anticipo (estado);
CREATE INDEX idx_anticipo_area           ON anticipo (area_general, area);
CREATE INDEX idx_anticipo_factura        ON anticipo (factura_subida);
CREATE INDEX idx_anticipo_solicitante    ON anticipo (LOWER(solicitante));
CREATE INDEX idx_anticipo_codigo         ON anticipo (codigo_anticipo);
CREATE INDEX idx_anticipo_pendientes     ON anticipo (LOWER(email_usuario), factura_subida, fecha)
    WHERE factura_subida = FALSE;

-- Busqueda de texto libre sobre los campos que la Power App permitia filtrar.
CREATE INDEX idx_anticipo_busqueda ON anticipo USING GIN (
    to_tsvector('simple',
        COALESCE(razon_social, '') || ' ' || COALESCE(ruc_beneficiario, '') || ' ' ||
        COALESCE(referencia_bl, '') || ' ' || COALESCE(referencia_bk, '') || ' ' ||
        COALESCE(solicitante, '') || ' ' || COALESCE(concepto, '') || ' ' ||
        COALESCE(codigo_anticipo, '') || ' ' || COALESCE(cliente, '') || ' ' ||
        COALESCE(n_factura, ''))
);

-- -------------------------------------------------------------------------------------
-- 2. Catalogos normalizados a partir de 'LISTA DE CUENTAS BANCARIAS'
--    En SharePoint esa lista apila ~8 catalogos independientes en una sola tabla.
--    Aqui se separan en entidades reales.
-- -------------------------------------------------------------------------------------
CREATE TABLE beneficiario (
    id                  BIGSERIAL PRIMARY KEY,
    sp_item_id          BIGINT,
    titulo              TEXT NOT NULL,
    ruc                 TEXT,
    cuenta_bancaria     TEXT,
    moneda              TEXT,
    activo              BOOLEAN NOT NULL DEFAULT TRUE,
    actualizado_en      TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
-- Un beneficiario no puede aparecer dos veces: la lista original tenia titulos duplicados
-- y el LookUp de la Power App resolvia al primero, con riesgo de traer el RUC equivocado.
CREATE UNIQUE INDEX ux_beneficiario_titulo ON beneficiario (LOWER(TRIM(titulo)));
CREATE INDEX idx_beneficiario_ruc ON beneficiario (ruc);

CREATE TABLE ejecutivo (
    id                  BIGSERIAL PRIMARY KEY,
    sp_item_id          BIGINT,
    nombre              TEXT NOT NULL,
    email               TEXT,
    area_clave          TEXT NOT NULL,   -- columna 'dry-reefer': DRY, REEFER, COSTOS, ...
    activo              BOOLEAN NOT NULL DEFAULT TRUE,
    actualizado_en      TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
CREATE UNIQUE INDEX ux_ejecutivo_nombre_area ON ejecutivo (LOWER(TRIM(nombre)), area_clave);
CREATE INDEX idx_ejecutivo_email ON ejecutivo (LOWER(email));

CREATE TABLE catalogo_valor (
    id                  BIGSERIAL PRIMARY KEY,
    tipo                TEXT NOT NULL,   -- CLIENTE | LINEA_BUDGET | PROVEEDOR_TRANSPORTE | CLIENTE_ARRUMAJE
    valor               TEXT NOT NULL,
    activo              BOOLEAN NOT NULL DEFAULT TRUE,
    actualizado_en      TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
CREATE UNIQUE INDEX ux_catalogo_valor ON catalogo_valor (tipo, LOWER(TRIM(valor)));
CREATE INDEX idx_catalogo_tipo ON catalogo_valor (tipo, activo);

-- -------------------------------------------------------------------------------------
-- 3. Reglas de negocio (antes hardcodeadas dentro de los flujos de Power Automate)
-- -------------------------------------------------------------------------------------
CREATE TABLE area_general (
    clave               TEXT PRIMARY KEY,
    etiqueta            TEXT NOT NULL,
    requiere_subarea    BOOLEAN NOT NULL DEFAULT FALSE,
    formulario          TEXT NOT NULL DEFAULT 'COMPLETO',  -- COMPLETO | REDUCIDO
    orden               INTEGER NOT NULL DEFAULT 0,
    activo              BOOLEAN NOT NULL DEFAULT TRUE
);

CREATE TABLE area (
    id                  BIGSERIAL PRIMARY KEY,
    area_general_clave  TEXT NOT NULL REFERENCES area_general (clave) ON DELETE CASCADE,
    etiqueta            TEXT NOT NULL,
    clave_aprobacion    TEXT NOT NULL,   -- se compara contra ejecutivo.area_clave
    orden               INTEGER NOT NULL DEFAULT 0,
    activo              BOOLEAN NOT NULL DEFAULT TRUE
);
CREATE UNIQUE INDEX ux_area ON area (area_general_clave, LOWER(etiqueta));

CREATE TABLE aprobador_regla (
    id                  BIGSERIAL PRIMARY KEY,
    area_clave          TEXT NOT NULL,
    importe_min         NUMERIC(18, 2) NOT NULL DEFAULT 0,
    importe_max         NUMERIC(18, 2),          -- NULL = sin limite superior
    email               TEXT NOT NULL,
    orden               INTEGER NOT NULL DEFAULT 0,
    activo              BOOLEAN NOT NULL DEFAULT TRUE
);
CREATE INDEX idx_aprobador_regla ON aprobador_regla (area_clave, activo);

CREATE TABLE concepto (
    id                  BIGSERIAL PRIMARY KEY,
    area_general_clave  TEXT NOT NULL,
    etiqueta            TEXT NOT NULL,
    iniciales           TEXT,             -- NULL = derivar de las 2 primeras letras
    permite_texto_libre BOOLEAN NOT NULL DEFAULT FALSE,
    orden               INTEGER NOT NULL DEFAULT 0,
    activo              BOOLEAN NOT NULL DEFAULT TRUE
);
CREATE UNIQUE INDEX ux_concepto ON concepto (area_general_clave, LOWER(etiqueta));

-- Prefijos de codigo de anticipo por concepto, con independencia del area.
CREATE TABLE concepto_inicial (
    concepto            TEXT PRIMARY KEY,
    iniciales           TEXT NOT NULL
);

-- -------------------------------------------------------------------------------------
-- 4. Estado propio de la aplicacion
-- -------------------------------------------------------------------------------------
CREATE TABLE justificacion (
    id                  BIGSERIAL PRIMARY KEY,
    anticipo_sp_id      BIGINT NOT NULL,
    email_usuario       TEXT NOT NULL,
    texto               TEXT NOT NULL,
    estado              TEXT NOT NULL DEFAULT 'PENDIENTE'
        CHECK (estado IN ('PENDIENTE', 'ACEPTADA', 'RECHAZADA')),
    creado_en           TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    revisado_por        TEXT,
    revisado_en         TIMESTAMPTZ,
    comentario_revision TEXT
);
CREATE INDEX idx_justificacion_anticipo ON justificacion (anticipo_sp_id);
CREATE INDEX idx_justificacion_usuario  ON justificacion (LOWER(email_usuario), estado);

CREATE TABLE bloqueo (
    id                  BIGSERIAL PRIMARY KEY,
    email_usuario       TEXT NOT NULL,
    motivo              TEXT NOT NULL,
    detalle             JSONB,
    activo              BOOLEAN NOT NULL DEFAULT TRUE,
    creado_en           TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    resuelto_en         TIMESTAMPTZ,
    resuelto_por        TEXT,
    nota_resolucion     TEXT
);
CREATE INDEX idx_bloqueo_usuario ON bloqueo (LOWER(email_usuario), activo);

CREATE TABLE apelacion (
    id                  BIGSERIAL PRIMARY KEY,
    bloqueo_id          BIGINT REFERENCES bloqueo (id) ON DELETE SET NULL,
    email_usuario       TEXT NOT NULL,
    texto               TEXT NOT NULL,
    estado              TEXT NOT NULL DEFAULT 'PENDIENTE'
        CHECK (estado IN ('PENDIENTE', 'APROBADA', 'RECHAZADA')),
    creado_en           TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    resuelto_en         TIMESTAMPTZ,
    resuelto_por        TEXT,
    respuesta           TEXT
);
CREATE INDEX idx_apelacion_usuario ON apelacion (LOWER(email_usuario), estado);
CREATE INDEX idx_apelacion_estado  ON apelacion (estado, creado_en DESC);

-- Resultado de la lectura automatica de cada factura.
CREATE TABLE factura_extraida (
    id                  BIGSERIAL PRIMARY KEY,
    anticipo_sp_id      BIGINT NOT NULL,
    envio_id            BIGINT,
    archivo_nombre      TEXT NOT NULL,
    numero_factura      TEXT,
    total               NUMERIC(18, 2),
    shipping_reference  TEXT,
    respuesta_cruda     JSONB,
    creado_en           TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
CREATE INDEX idx_factura_extraida_anticipo ON factura_extraida (anticipo_sp_id);

-- Cada intento de rendicion, con el resultado de la conciliacion de montos y BL.
CREATE TABLE envio_factura (
    id                     BIGSERIAL PRIMARY KEY,
    anticipo_sp_id         BIGINT NOT NULL,
    email_usuario          TEXT NOT NULL,
    archivos               INTEGER NOT NULL DEFAULT 0,
    total_extraido         NUMERIC(18, 2),
    importe_anticipo       NUMERIC(18, 2),
    diferencia             NUMERIC(18, 2),
    monto_coincide         BOOLEAN,
    bl_coincide            BOOLEAN,
    referencias_extraidas  TEXT,
    numeros_factura        TEXT,
    requirio_confirmacion  BOOLEAN NOT NULL DEFAULT FALSE,
    confirmado_por_usuario BOOLEAN NOT NULL DEFAULT FALSE,
    estado                 TEXT NOT NULL DEFAULT 'PENDIENTE'
        CHECK (estado IN ('PENDIENTE', 'CONFIRMACION_REQUERIDA', 'COMPLETADO', 'FALLIDO', 'CANCELADO')),
    error                  TEXT,
    creado_en              TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    completado_en          TIMESTAMPTZ
);
CREATE INDEX idx_envio_factura_anticipo ON envio_factura (anticipo_sp_id, creado_en DESC);
CREATE INDEX idx_envio_factura_usuario  ON envio_factura (LOWER(email_usuario), estado);

-- -------------------------------------------------------------------------------------
-- 5. Infraestructura: credenciales, cache de usuarios SharePoint, auditoria, sincronizacion
-- -------------------------------------------------------------------------------------

-- Los refresh tokens de Entra rotan en cada uso: hay que persistir el nuevo o la cadena muere.
CREATE TABLE ms_credential (
    audiencia           TEXT PRIMARY KEY,      -- GRAPH | SHAREPOINT | MAIL
    client_id           TEXT NOT NULL,
    scope               TEXT NOT NULL,
    refresh_token       TEXT,
    actualizado_en      TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    ultimo_error        TEXT,
    ultimo_error_en     TIMESTAMPTZ
);

-- LookupId de la 'User Information List', necesario para escribir columnas de tipo persona.
CREATE TABLE sp_user (
    email               TEXT PRIMARY KEY,
    lookup_id           INTEGER NOT NULL,
    display_name        TEXT,
    actualizado_en      TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE TABLE audit_log (
    id                  BIGSERIAL PRIMARY KEY,
    ts                  TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    actor_email         TEXT,
    ip                  TEXT,
    accion              TEXT NOT NULL,
    recurso             TEXT,
    resultado           TEXT NOT NULL,        -- OK | DENEGADO | ERROR
    detalle             JSONB,
    user_agent          TEXT,
    request_id          TEXT
);
CREATE INDEX idx_audit_ts       ON audit_log (ts DESC);
CREATE INDEX idx_audit_actor    ON audit_log (LOWER(actor_email), ts DESC);
CREATE INDEX idx_audit_accion   ON audit_log (accion, ts DESC);
CREATE INDEX idx_audit_anomalia ON audit_log (ip, ts DESC) WHERE resultado <> 'OK';

CREATE TABLE sync_state (
    clave               TEXT PRIMARY KEY,
    delta_link          TEXT,
    ultima_ejecucion    TIMESTAMPTZ,
    ultimo_error        TEXT,
    elementos_procesados BIGINT NOT NULL DEFAULT 0
);

-- Evita que un doble clic o un reintento de red genere dos anticipos identicos.
CREATE TABLE idempotency_key (
    clave               TEXT PRIMARY KEY,
    email_usuario       TEXT NOT NULL,
    endpoint            TEXT NOT NULL,
    respuesta           JSONB,
    estado              TEXT NOT NULL DEFAULT 'EN_PROCESO'
        CHECK (estado IN ('EN_PROCESO', 'COMPLETADO', 'FALLIDO')),
    creado_en           TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    expira_en           TIMESTAMPTZ NOT NULL DEFAULT NOW() + INTERVAL '24 hours'
);
CREATE INDEX idx_idempotency_expira ON idempotency_key (expira_en);

-- Contadores propios (por ejemplo, el correlativo FFWW si algun dia deja de vivir en SharePoint).
CREATE TABLE secuencia (
    clave               TEXT PRIMARY KEY,
    valor               BIGINT NOT NULL DEFAULT 0,
    actualizado_en      TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
