-- Sede del anticipo: columna de eleccion "Sede" (CLL o PAI) añadida en SharePoint el 2026-09-14.
--
-- Sin CHECK a proposito: el espejo refleja lo que diga SharePoint, y si alli se agrega una
-- opcion nueva la sincronizacion no debe fallar por ello. La lista que valida el alta vive en
-- el backend (Sedes.OPCIONES).
--
-- Queda vacia en todo lo anterior y en lo que siga creando la Power App sin rellenarla.
ALTER TABLE anticipo ADD COLUMN sede VARCHAR(20);

CREATE INDEX idx_anticipo_sede ON anticipo (sede);
