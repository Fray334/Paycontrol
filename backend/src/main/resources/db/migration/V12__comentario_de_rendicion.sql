-- Comentario opcional de quien rinde la factura.
--
-- Vive en el envio y no en la peticion porque la rendicion tiene dos fases: se analiza, y si
-- hay discrepancias se confirma despues, en otra peticion y quiza tras recargar la pagina.
-- Guardado aqui sobrevive a esa pausa sin que el navegador tenga que volver a mandarlo.
--
-- Al completarse el envio pasa a ser el comentario del evento ENVIO o SUBSANACION del
-- expediente, que es donde se lee. No se escribe en SharePoint: es informacion interna.
ALTER TABLE envio_factura ADD COLUMN comentario TEXT;

ALTER TABLE envio_factura ADD CONSTRAINT envio_comentario_longitud
    CHECK (comentario IS NULL OR char_length(comentario) <= 1000);
