-- Rol TABLERO: acceso al tablero de pendientes por rendir.
--
-- Es un rol de lectura: no mueve expedientes ni toca anticipos, solo mira cuanto y a quien se le
-- debe rendir. Por eso se concede aparte de las bandejas del flujo documental, y por eso los
-- administradores de area lo tienen sin necesidad de que nadie se lo asigne: ya ven su area.

ALTER TABLE usuario_rol DROP CONSTRAINT usuario_rol_valido;
ALTER TABLE usuario_rol ADD CONSTRAINT usuario_rol_valido
    CHECK (rol IN ('COSTOS', 'MESA_PARTES', 'CONTABILIDAD', 'TABLERO'));

COMMENT ON TABLE usuario_rol IS
    'Roles concedidos desde el panel de administracion. COSTOS, MESA_PARTES y CONTABILIDAD '
    'atienden bandejas del flujo documental; TABLERO solo abre el tablero de pendientes.';
