-- Repositorio documental del anticipo.
--
-- Reune dos cosas que hoy viven separadas y ninguna es consultable desde la aplicacion:
--
--   1. Los adjuntos que ya estan en SharePoint (la factura y sus respaldos). Se replica su
--      ficha siempre; el contenido se trae la primera vez que alguien lo abre y queda cacheado.
--      Traer los 3 642 de golpe seria cargar gigabytes que en su mayoria nadie va a mirar.
--   2. Los documentos que nacen en el flujo interno —acta, orden de compra, sustentos de una
--      subsanacion— que no existen en SharePoint y para los que esta tabla es el original.
--
-- 'origen' distingue cual es cual, y de ahi sale la regla: si es SHAREPOINT se puede volver a
-- descargar del origen, si es APLICACION esta fila es la unica copia y borrarla pierde el
-- documento.

CREATE TABLE documento (
    id             BIGSERIAL PRIMARY KEY,
    anticipo_sp_id BIGINT NOT NULL,
    origen         TEXT NOT NULL,
    tipo           TEXT NOT NULL,
    nombre         TEXT NOT NULL,
    content_type   TEXT,
    tamano         BIGINT,
    sha256         TEXT,
    -- Ruta en el sitio, para poder recuperar el contenido de SharePoint cuando haga falta.
    ruta_servidor  TEXT,
    -- Nulo mientras no se haya traido. Para los de origen APLICACION nunca es nulo.
    contenido      BYTEA,
    descargado_en  TIMESTAMPTZ,
    subido_por     TEXT,
    nota           TEXT,
    activo         BOOLEAN NOT NULL DEFAULT TRUE,
    creado_en      TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    actualizado_en TIMESTAMPTZ NOT NULL DEFAULT NOW(),

    CONSTRAINT documento_origen_valido CHECK (origen IN ('SHAREPOINT', 'APLICACION')),
    CONSTRAINT documento_tipo_valido
        CHECK (tipo IN ('FACTURA', 'ACTA', 'ORDEN_COMPRA', 'SUSTENTO', 'CONSTANCIA', 'OTRO')),
    -- Un documento propio sin bytes seria una ficha que no lleva a ninguna parte.
    CONSTRAINT documento_propio_con_contenido
        CHECK (origen <> 'APLICACION' OR contenido IS NOT NULL)
);

-- El nombre identifica al adjunto dentro del elemento: SharePoint no admite dos iguales.
CREATE UNIQUE INDEX documento_sharepoint_unico
    ON documento (anticipo_sp_id, nombre) WHERE origen = 'SHAREPOINT';

CREATE INDEX documento_por_anticipo ON documento (anticipo_sp_id) WHERE activo;
CREATE INDEX documento_sin_contenido ON documento (anticipo_sp_id) WHERE contenido IS NULL;

-- Cuando se replico por ultima vez el catalogo de adjuntos de cada anticipo.
--
-- Va aparte porque enumerar adjuntos exige una llamada REST POR ELEMENTO: no hay forma de
-- pedirle a SharePoint los adjuntos de 4 433 items de una vez. Con esta marca la reconciliacion
-- puede repasar solo lo que cambio o lo que nunca se miro, en vez de barrer la lista entera.
ALTER TABLE anticipo ADD COLUMN documentos_revisados_en TIMESTAMPTZ;

-- 'adjuntos_count' venia de la columna "Datos adjuntos" del CSV, que en SharePoint es un
-- indicador si/no, no un contador; y la sincronizacion en vivo no lo tocaba nunca. Por eso un
-- anticipo con cuatro archivos mostraba 0 o 1. Pasa a calcularse desde 'documento'.
COMMENT ON COLUMN anticipo.adjuntos_count IS
    'Numero de documentos replicados. Lo recalcula la sincronizacion del catalogo; el valor '
    'heredado del CSV era un indicador si/no y no se debe interpretar como cantidad.';
