# Tipo de anticipo: «Pago por anticipo» y «Anticipo directo»

Pedido el 26/09/2026, antes de la fase 6 de las observaciones del 22/09.

## Los dos tipos

| | Pago por anticipo | Anticipo directo |
|---|---|---|
| Orden | se pide → se aprueba → contabilidad (`pdf_generado`) → se paga → se rinde la factura | la factura se sube **al pedirlo**; después se aprueba, contabilidad y el pago |
| Factura | se rinde en Historial y rendición | se adjunta en el formulario de solicitud |
| A Costos | al rendir | cuando llega `pdf_generado`, solo o a mano |

Los dos se guardan en la columna `Tipo_anticipo` de SharePoint, que existe desde hace tiempo pero
es **texto libre y está vacía en los 4 668 anticipos** (comprobado el 26/09). Los valores los fija
PayControl: `Pago por anticipo` y `Anticipo directo`. Vacío cuenta como «Pago por anticipo»: los
antiguos no se pueden distinguir, tampoco los directos que registró la Power App.

## Decisiones (26/09/2026)

1. **Formulario**: nuevo campo «Tipo de anticipo», por defecto «Pago por anticipo». Con
   «Anticipo directo» aparece la zona para subir las facturas (PDF o ZIP, como al rendir), y es
   obligatorio adjuntar al menos una.
2. **FFWD no tiene el campo**: siempre «Pago por anticipo» hasta que se decida cómo sería un
   directo de FFWD. El servidor rechaza un directo de FFWD.
3. **Orden de escritura en SharePoint** para el directo: campos del formulario → adjuntos →
   código y aprobadores. El flujo de aprobación se dispara «cuando se modifica un elemento»; con
   los adjuntos antes de los aprobadores sale **una** aprobación, no dos.
4. **Lectura de las facturas** con Gemini al registrar, contra el importe, la moneda y el BL/BK
   del formulario. Si no cuadra: se enseñan las diferencias y se pide «Registrar de todos modos»
   con comentario opcional, como al rendir. Lo leído va a `Observaciones` y el número de factura a
   `NFactura`; `factura_subida` queda en true.
5. **Estado «Pendiente»** al registrar, no «Enviado a costos» como hace la Power App.
6. **Envío a Costos**:
   - **automático** en la sincronización, en cuanto `pdf_generado` pasa a true;
   - **a mano** por el ejecutivo o quien lo registró, **solo con `pdf_generado` en true** (por si
     el automático aún no pasó): comentario obligatorio y, opcionalmente, más archivos (otra
     factura o la constancia de pago).
   En los dos casos: «Enviado a costos» en SharePoint y el expediente entra en la bandeja de Costos.
   Desde ahí, el mismo recorrido que un «Pago por anticipo».
7. Mientras espera el PDF, un directo **no es deuda**: no bloquea ni cuenta como pendiente de
   factura, porque la factura ya está.

## Aprobación

1. Registrar un «Anticipo directo» de prueba con una factura que cuadre → en SharePoint queda
   `Tipo_anticipo = Anticipo directo`, Estado «Pendiente», la factura adjunta, las Observaciones con
   lo leído, y llega **una sola** aprobación.
2. Registrar otro con una factura que no cuadre → aparecen las diferencias; «Registrar de todos
   modos» lo registra y deja «confirmado con diferencias» en Observaciones.
3. Aprobado y con `pdf_generado` en true → en la siguiente sincronización pasa solo a «Enviado a
   costos» y aparece en la bandeja de Costos. (O antes, a mano, desde Historial con un comentario.)
4. En FFWD el campo no aparece.
5. Un «Pago por anticipo» se registra y rinde igual que hasta ahora.
