-- Lectura de facturas con Gemini: memoria de lo ya leido y consumo diario.
--
-- El limite del modelo es de 15 llamadas por minuto y 500 por dia, asi que cada llamada
-- que no haga falta es tiempo de espera para quien rinde y cuota que se le quita a otro.

-- Lo ya leido, por huella del archivo: el mismo PDF no se vuelve a mandar nunca.
-- Ocurre mas de lo que parece: reintentos tras un fallo de red, envios descartados y
-- vueltos a subir, y la misma factura rendida contra otro anticipo.
CREATE TABLE lectura_factura_cache (
    huella          char(64) NOT NULL,
    modelo          varchar(60) NOT NULL,
    version_prompt  smallint NOT NULL,
    facturas        jsonb NOT NULL,
    bytes           integer NOT NULL,
    usos            integer NOT NULL DEFAULT 1,
    creado_en       timestamptz NOT NULL DEFAULT NOW(),
    ultimo_uso_en   timestamptz NOT NULL DEFAULT NOW(),
    PRIMARY KEY (huella, modelo, version_prompt)
);

COMMENT ON TABLE lectura_factura_cache IS
    'Facturas extraidas por archivo. La clave incluye modelo y version del prompt: si cambia '
    'cualquiera de los dos, la lectura se rehace en vez de servir un resultado de otra epoca.';

-- Consumo por dia, para respetar el tope diario aunque el backend se reinicie.
CREATE TABLE gemini_uso_diario (
    dia             date PRIMARY KEY,
    llamadas        integer NOT NULL DEFAULT 0,
    tokens_entrada  bigint NOT NULL DEFAULT 0,
    tokens_salida   bigint NOT NULL DEFAULT 0,
    documentos      integer NOT NULL DEFAULT 0,
    desde_cache     integer NOT NULL DEFAULT 0,
    reintentos      integer NOT NULL DEFAULT 0,
    actualizado_en  timestamptz NOT NULL DEFAULT NOW()
);

COMMENT ON TABLE gemini_uso_diario IS
    'Una fila por dia (zona America/Lima). Sirve para cortar antes de agotar la cuota y para '
    'saber cuanto se esta gastando de verdad.';
