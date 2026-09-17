-- Busqueda de anticipos por cualquier trozo de cualquier campo, como la de SharePoint.
--
-- Hasta aqui el historial usaba to_tsvector/plainto_tsquery, que compara palabras enteras:
-- "5012" no encontraba "VB5012-08-26" porque para el diccionario esa es una sola palabra.
-- Ahora se busca por subcadena (LIKE '%5012%') sobre una columna que junta todos los campos,
-- en minusculas y sin tildes, con un indice de trigramas para que no sea un recorrido completo.
--
-- La columna es generada: Postgres la mantiene sola en cada INSERT/UPDATE, asi que ni la
-- sincronizacion ni el alta tienen que acordarse de ella. lower() y translate() son inmutables,
-- que es lo que exige una columna generada; unaccent() no lo es, de ahi el translate().
CREATE EXTENSION IF NOT EXISTS pg_trgm;

ALTER TABLE anticipo ADD COLUMN texto_busqueda TEXT GENERATED ALWAYS AS (
    translate(lower(
        COALESCE(codigo_anticipo, '') || ' ' || sp_id::text || ' ' ||
        COALESCE(razon_social, '') || ' ' || COALESCE(titulo, '') || ' ' ||
        COALESCE(ruc_beneficiario, '') || ' ' || COALESCE(referencia_bl, '') || ' ' ||
        COALESCE(referencia_bk, '') || ' ' || COALESCE(integral, '') || ' ' ||
        COALESCE(solicitante, '') || ' ' || COALESCE(email_usuario, '') || ' ' ||
        COALESCE(concepto, '') || ' ' || COALESCE(cliente, '') || ' ' ||
        COALESCE(n_factura, '') || ' ' || COALESCE(observaciones, '') || ' ' ||
        COALESCE(area_general, '') || ' ' || COALESCE(area, '') || ' ' ||
        COALESCE(estado, '') || ' ' || COALESCE(tipo_operacion, '') || ' ' ||
        COALESCE(sede, '') || ' ' || COALESCE(moneda, '') || ' ' ||
        COALESCE(importe::text, '') || ' ' || COALESCE(cuenta_corriente, '')
    ), 'áéíóúüñàèìòùâêîôû', 'aeiouunaeiouaeiou')
) STORED;

CREATE INDEX idx_anticipo_texto_busqueda ON anticipo USING gin (texto_busqueda gin_trgm_ops);
