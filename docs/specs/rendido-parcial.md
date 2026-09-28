# Fase 6 — Rendido parcial (punto 11 de las observaciones del 22/09)

Diseño acordado el 27/09/2026 y aprobado el mismo día con los ajustes de abajo.

## El caso

Un anticipo de 1 652 se rinde con facturas por 1 534. Hoy solo cabe «rendir de todos modos» y el
saldo de 118 se pierde de vista; en los datos hay dos casos resueltos a mano en Observaciones
(«Se aplicó como parcial, saldo sobrante…»). No existe un Estado «Rendido parcial».

## Decisiones (27/09/2026)

1. **Un elemento de SharePoint por parte**, cada uno con su importe, su factura y su Estado.
2. **El original es lo rendido**: baja su importe a lo facturado, su código pasa a llevar `-1`
   y sigue a Costos con su factura. Todo lo demás del original no cambia.
3. **El saldo es un elemento nuevo**, igual que el original salvo el código y el importe:
   pendiente de factura, del mismo ejecutivo.
4. **Solo se parte lo aprobado y enviado a contabilidad**: `Status_aprob = Approved` y
   `pdf_generado = true`; la constancia es deseable pero no obligatoria.
5. **Creación sin segunda aprobación**: el elemento nuevo se crea ya con
   `Status_aprob = Approved` (y `pdf_generado`, `constancia_enviada` copiados del original), y
   *después* se le ponen los aprobadores. El flujo de aprobación solo arranca con aprobadores y
   «Pending Approval», así que no se dispara. Ningún flujo mira `pdf_generado` (el PDF se genera
   con un botón que filtra por él).
6. **El saldo tiene plazo nuevo**: 15 días desde la rendición parcial, no desde el registro.
7. **Cerrar un saldo sin factura**, tres vías, y el Estado queda **«Aplicado»** en SharePoint:
   - con **constancia de devolución** (el proveedor devolvió el dinero);
   - el **administrador** (general o del área) con un motivo;
   - **quien rinde o Costos** con un comentario obligatorio y un documento opcional. **Solo en
     los saldos** (anticipos nacidos de una partición): un anticipo original nunca se cierra así;
     si Costos lo devuelve, se responde con un comentario como hasta ahora.
   El comentario y el documento se quedan **solo en PayControl**: en Observaciones llenarían la
   columna.
8. **El pago se hereda**: si se rinde, está pagado. Cada saldo lleva `constancia_enviada` como el
   original y **se le copian las constancias adjuntas** en SharePoint; PayControl lo cuenta como
   pagado aunque no haya constancia, por ser parte de un anticipo pagado.
9. **Trazabilidad**: el importe original y cada partición quedan registrados en PayControl, con
   una vista para ver todos los anticipos que se han partido.

## Códigos

Numeración plana sobre el código raíz, para que se lea de un vistazo:

| Paso | Elementos |
|---|---|
| Registro | `VB4094-06-26` · 1 652 |
| 1.ª partición (factura 1 534) | `VB4094-06-26-1` · 1 534 (el original, a Costos) · `VB4094-06-26-2` · 118 (saldo) |
| 2.ª partición del saldo (factura 100) | `VB4094-06-26-2` · 100 (a Costos) · `VB4094-06-26-3` · 18 (saldo) |

Lo rendido conserva su código si ya tenía sufijo; el saldo nuevo toma el siguiente número libre
de la raíz. En FFWD igual: `FFWD-PC0218-1`, `-2`. No consume el contador de FFWD-PC.

## Flujo al rendir

En «Rendir», cuando lo facturado es **menor** que el importe (y no es un múltiplo), además de
«Rendir de todos modos» aparece **«Rendir como parcial»**, que dice cuánto quedará de saldo.
Al confirmarlo, en este orden:

1. **Se crea el saldo** en SharePoint (campos copiados, importe = saldo, código siguiente,
   Estado «Pendiente», sin factura) y después sus aprobadores. Si esto falla no se ha tocado nada.
2. **Se ajusta el original**: importe = lo facturado, código con sufijo.
3. **Se rinde el original** exactamente como hoy (adjuntos, lectura, «Enviado a costos», o
   «Rendido a contabilidad» con correo si es FFWD).
4. Espejo, registro de la partición y auditoría.

Si un paso posterior al 1 falla, la partición queda marcada «incompleta» y se reintenta desde
Administración; nunca se crea un segundo saldo para la misma partición.

## Lo que cambia en PayControl

- **V27**: tabla `particion` (raíz, original, saldo nuevo, importes antes y después, códigos,
  quién y cuándo, estado) y tabla `cierre_saldo` (vía, motivo, documento, quién y cuándo).
- **Situación**: un saldo cuenta como pagado aunque su propia constancia no esté, si el original
  lo estaba; su plazo de gracia se cuenta desde la partición. Un «Aplicado» es cerrado.
- **Historial**: en el detalle, «Partido de …» / «Saldo en …» con enlace entre las partes; en
  los saldos, «Cerrar saldo sin factura» para quien rinde, Costos y administradores.
- **Administración → Particiones**: lista de todos los anticipos partidos, con importe original,
  partes, saldos abiertos y cerrados, y reintento de las incompletas.
- Tablero, avisos y bloqueo cuentan cada parte como un anticipo más; su plazo de gracia se mide
  desde `inicio_plazo` de la vista (la partición para un saldo, la Fecha para el resto).
- **Bandeja de Costos**: lista de saldos abiertos con «Cerrar sin factura», porque un saldo no es
  un expediente y el Historial solo enseña a cada uno lo suyo.

**Hecho** (V27, 28/09/2026). Probado sin escribir en SharePoint sobre VB5566-09-26 (307,54 con una
factura de 118,00): se crea `-2` por 189,54 ya «Approved», con `pdf_generado` y constancia
copiados y sin aprobadores; después sus aprobadores y la constancia adjunta; el original pasa a
`-1` por 118,00 y se rinde a Costos. El saldo queda pendiente de factura, pagado, con plazo desde
la partición. Cerrarlo escribe solo «Aplicado»; cerrar el original o una devolución sin documento
se rechaza.

## A tener en cuenta

- Cerrar un saldo con solo un comentario le permite a quien rinde salir del bloqueo por su cuenta.
  Se acepta porque solo vale para saldos, que son poco comunes, y queda registrado y visible en
  Administración → Particiones.
- La columna Fecha del saldo es la del original (es una copia); el plazo nuevo lo lleva PayControl
  desde la fecha de la partición.

## Aprobación

1. Rendir un anticipo de prueba con una factura menor → «Rendir como parcial» → en SharePoint el
   original queda con `-1`, el importe facturado y «Enviado a costos»; aparece `-2` con el saldo,
   «Pendiente», aprobado, **sin nueva aprobación**.
2. El `-2` sale en Historial como pendiente de factura con plazo nuevo, y se puede rendir o partir
   otra vez (`-3`).
3. Cerrar un saldo por cada una de las tres vías → «Aplicado» en SharePoint; motivo y documento
   solo en PayControl.
4. Administración → Particiones muestra el anticipo con su importe original y todas sus partes.
