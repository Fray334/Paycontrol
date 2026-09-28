# Observaciones del 22/09/2026 — plan por fases

Doce observaciones, agrupadas por lo que comparten. El orden no es el de la lista: primero lo que
está roto, después la regla de negocio de la que dependen los demás, y al final lo destructivo.

Cada fase termina con **criterios de aprobación**: lo que tienes que ver para darla por buena y
pasar a la siguiente.

---

## Fase 1 — Lo que está roto (puntos 1, 3, 7 y 8)

| # | Síntoma | Causa encontrada |
|---|---|---|
| 1 | El botón «Eliminar» de documentos es un cuadro rojo | La clase `.boton-peligro` que añadí para el diálogo de confirmación pinta fondo rojo; el botón ya la usaba con texto rojo → rojo sobre rojo |
| 3 | La corrección de datos da error | La tabla `expediente_evento` solo admite ciertos tipos de evento y `EDICION` no estaba. Peor: SharePoint se escribía **antes** que el evento, así que el cambio llegaba a SharePoint y la aplicación decía que había fallado |
| 3 | Los campos no validan | El formulario de corrección era texto libre; el de alta usa catálogos, listas por documento y opciones cerradas |
| 7 | «Volver a rendir» no se puede cancelar | El panel de rendición no tenía botón de salida antes del análisis |
| 8 | Desbordamiento lateral al rendir | Toda celda de `.tabla-historial` lleva `white-space: nowrap`, y el detalle desplegado es una celda más: ningún párrafo se partía. El anclaje que puse medía contra la ventana (`100vw`) y no contra la tabla, que es más estrecha por el menú lateral |

**Aprobación**

1. En Historial → un anticipo con documentos: «Eliminar» se ve como enlace rojo, legible.
2. Corregir datos en un anticipo devuelto por Costos: concepto como lista, tipo de operación como
   lista, BL/BK con una casilla por documento, cliente con buscador. Guardar → sin error, y el
   cambio se ve en SharePoint y en PayControl.
3. Pulsar «Volver a rendir» → aparece «Cancelar» y deja todo como estaba.
4. En una ventana estrecha, al rendir: ni el texto del recuadro de arrastre ni el comentario se
   salen por la derecha; no hace falta desplazarse de lado para leer el panel.

---

## Fase 2 — La regla del «pendiente» (puntos 5, 10 y 12)

Un solo modelo para bloqueo, tablero, avisos e historial. Hoy cada uno cuenta a su manera y por eso
el tablero puso a Pedro Zumarán en cabeza con anticipos que ya estaban rendidos.

**Estados de pago**, de `Status_aprob`, `pdf_generado` y `constancia_enviada`:

| Situación | Condición |
|---|---|
| Aprobado | `Status_aprob = Approved` |
| Enviado a contabilidad | lo anterior + `pdf_generado = true` |
| **Pagado** | lo anterior + (`constancia_enviada = true` **o** constancia de pago adjunta **o** el ejecutivo confirmó el pago) |
| **Pago por confirmar** | aprobado y enviado, pero sin ninguna de las tres pruebas de pago |

**Estados de rendición**, solo para lo pagado:

| Situación | Condición |
|---|---|
| **Pendiente de factura** | pagado y sin factura |
| **Pendiente de factura** también | `Estado = En revisión` (devuelto a quien rinde), siempre, con o sin prueba de pago |
| **Pendiente de cierre** | lo anterior + `Estado = Enviado a costos` (ya rindió, falta que Costos/Mesa/Contabilidad cierren) |
| Cerrado | `Estado = Rendido a contabilidad` o `Aplicado` |
| Fuera | `Anulado` |

- **Bloquea** solo el «Pendiente de factura» pagado, pasados los 15 días de gracia.
- **Pago por confirmar**: se pregunta al ejecutivo hasta que responda; nunca se da por pagado solo
  (revisado el 25/09, ver fase 3).
- **Tablero**: dos series por persona, «Pendiente de factura» y «Pendiente de cierre».

**Decisiones del 23/09/2026**

- Los 15 días de gracia se cuentan **desde el registro**: es la única fecha que existe para todos.
- Se pregunta por **los 217** pagos sin constancia, a ejecutivos, administradores de área y al
  administrador general; cualquiera de ellos puede confirmar. ~~Sin respuesta en 5 días, se da por
  pagado~~ (retirado el 25/09).
- **Corte de amnistía movido al 23/09/2026.** Desde hoy nadie queda bloqueado por lo anterior.
- ~~Rendir un anticipo con el pago por confirmar lo confirma~~ (retirado el 25/09: hay anticipos
  que se pagan después de enviar la factura).

**Hecho**: la regla vive en la vista `v_situacion_anticipo` (V19) y la leen bloqueo, tablero e
historial. Medido sobre los datos reales: 1 060 pendientes de factura, 217 pago por confirmar, 101
enviados a costos, 3 240 cerrados. Pedro Zumarán pasa de 848 k «pendientes» a 1 pendiente real: lo
demás eran 152 anticipos cerrados cuya bandera `factura_subida` nunca se marcó.

**Aprobación**: el tablero ya no muestra como pendiente nada «Rendido a contabilidad»; los
números de Pedro Zumarán cuadran con su Historial; un anticipo sin constancia de pago aparece como
«Pago por confirmar» y no bloquea.

## Fase 3 — Avisos (punto 6 y parte 2 del punto 5)

Correo y aviso dentro de la aplicación para quien tiene pendientes de factura vencidos o por
vencer (solo pagados, solo los suyos). Incluye la pregunta «¿se pagó?» del punto 5.

**Decisiones del 23/09/2026**: resumen semanal los lunes a las 8:00 y recordatorios a 3 días del
fin de la gracia y el día que vence; antes de escribir a nadie, una prueba que solo llega al
administrador que la pide.

**Hecho**
- Destinatarios: quien registró y el ejecutivo (su correo sale del catálogo de ejecutivos), los
  administradores de área con lo suyo y el general con todo. 69 destinatarios con los datos del 23/09.
- Modo en la base (`aviso_config`): PRUEBA, ACTIVO o APAGADO, cambiable desde Administración →
  Avisos. En PRUEBA no sale nada programado.
- Activar manda en el acto el primer resumen, con la pregunta por los pagos sin constancia.
  Diariamente a las 8:05 salen los recordatorios de vencimiento.
- Cada correo enseña los 20 más antiguos y cuántos quedan: la prueba dio 402 filas y 250 KB para
  una persona que registra en nombre de muchos, y Gmail recorta a partir de 102 KB.
- Aviso al entrar en la aplicación, solo si hay algo pendiente.

**Revisión del 24/09**
- Cada persona tiene dos direcciones de Microsoft que llegan al mismo buzón (la de la cuenta,
  `fpoma@pe.dpworld.com`, y la del buzón, `Fray.Poma@dpworld.com`). Se unen con `persona_alias` y
  se escribe a la del buzón: de 69 destinatarios se pasa a 46, sin correos repetidos.
- El resumen de administración se parte en dos tablas con los mismos anticipos: por ejecutivo (a
  nombre de quien se pidió, con nombre y correo) y por usuario que registra (su cuenta). Quien solo
  registra, como `mvilca@pe.dpworld.com`, aparece en la segunda.
- El resumen de la prueba lleva también la franja amarilla de PRUEBA.
- El aviso al entrar se ve solo en los módulos de Anticipos, no en Flujo documental ni en Sistema.
- Menú lateral plegable, como en la Power App: plegado queda una columna de iconos; se recuerda
  en cada navegador.

**Revisión del 25/09 — el pago solo se da por hecho con una prueba** (V22)
- Tres pruebas y ninguna más: `constancia_enviada`, una constancia adjunta, o que lo confirme una
  persona (el ejecutivo, quien lo registró o un administrador). `pdf_generado` y la factura adjunta
  no lo prueban: hay anticipos que se pagan después de enviar la factura (los «anticipos directos»,
  hoy contados y fuera del alcance de PayControl, pero que se abarcarán).
- Se retira el plazo de 5 días y la confirmación implícita al rendir. La pregunta se repite en cada
  resumen hasta que alguien responda.
- Con el pago por confirmar se puede adjuntar y rendir igual; rendido, se puede seguir confirmando
  en Historial hasta que se cierre (columna `pago_por_confirmar` de la vista).
- ~~«En revisión» sin prueba de pago pasa a «Pago por confirmar» y no bloquea~~ — corregido en V23:
  lo devuelto ya se rindió y pasó por Costos, Mesa de partes o Contabilidad; subsanarlo es un
  pendiente de quien rinde, conste el pago o no. Sigue siendo pendiente de factura y bloquea; si no
  hay prueba de pago, además se puede confirmar desde Historial.
- En el resumen de la prueba, las cuentas `…@pe.dpworld.com` sin nombre ni buzón vinculado van en
  una tabla aparte (17 de 46): registran pero no están en el catálogo de ejecutivos.

**Aprobación**: Administración → Avisos → «Enviarme una prueba» → llegan a tu buzón un resumen con
los 46 destinatarios y un ejemplo de cada tipo, marcados con su destinatario real; ninguno de ellos
recibe nada. El aviso al entrar aparece para quien tiene pendientes.

## Fase 4 — FFWD rinde y cierra (punto 9)

Rendir un anticipo de FFWD lo deja «Rendido a contabilidad», cierra el expediente y manda un
correo con las facturas adjuntas y el detalle. Para: Nicoll.Tulumba, dpwl.contabilidad. Copia:
dpwl.opsoceanff, Alexandra.Cordova, Jarol.LeonA.

**Hecho**
- SharePoint ya quedaba «Rendido a contabilidad» al rendir FFWD; el expediente, en cambio, nacía en
  la bandeja de Costos hasta que la sincronización lo cerraba (FFWD-PC0218: 55 s en Costos). Ahora
  nace cerrado, con el evento de envío que lo explica.
- Correo a Contabilidad con los archivos tal como se subieron y los datos de la rendición, del
  anticipo y del pago; avisa si se rindió con diferencias. Destinatarios en `application.yml`
  (`paycontrol.correo.rendicion-ffwd-*`).
- `sendMail` de Graph admite hasta 4 MB: se adjunta hasta 2,8 MB de archivos y el resto se nombra
  en el correo como «no adjuntado por tamaño» (está en SharePoint). El correo nunca deja de salir
  por un archivo grande.
- Si el correo falla, la rendición sigue hecha: queda en auditoría y quien rinde lo ve en pantalla.
- Tras rendir, Historial enseña el resultado (antes el panel se cerraba y el mensaje se perdía).
- `FFWD_CORREO_PRUEBA` en `.env`: con valor, el correo va solo a esa dirección con la franja de
  PRUEBA diciendo a quién habría ido. Puesto en `fray.poma@dpworld.com` para la aprobación.

**Aprobación**: rinde un anticipo FFWD de prueba en Historial → queda «Rendido a contabilidad» y
«Cerrado», el recorrido del expediente muestra un solo envío a cerrado, y te llega el correo marcado
PRUEBA con las facturas adjuntas. Aprobado, se vacía `FFWD_CORREO_PRUEBA` y se reinicia el backend.

## Fase 5 — Anular y reasignar (punto 4)

Administradores (general y de área): anular (Estado «Anulado», cierra el expediente, 5 minutos
para deshacer) y reasignar el ejecutivo, que los propios ejecutivos no pueden hacer.

**Hecho** (V24)
- En Historial, al abrir un anticipo, el administrador general y el del área ven «Reasignar
  ejecutivo» y «Anular anticipo». No aparecen en anticipos anulados ni cerrados («Rendido a
  contabilidad», «Aplicado»). El servidor vuelve a comprobar el permiso con el área del anticipo.
- Las dos acciones piden motivo (5 a 500 caracteres) y se escriben primero en SharePoint; si falla,
  no se cambia nada. Cada una deja fila en `anulacion` / `reasignacion` aunque no haya expediente,
  un evento en el expediente si lo hay, y auditoría.
- Anular: confirmación con los datos del anticipo; «Anulado» en SharePoint; si estaba rendido, el
  expediente se cierra. Durante 5 minutos, «Deshacer anulación» con cuenta atrás: vuelve al Estado
  y al expediente de antes. No se deshace si alguien cambió el anticipo entretanto.
- Reasignar: a un ejecutivo activo de la cadena de aprobación del área (o de todos, si el área no
  está en el catálogo). Cambia el Solicitante y, con él, quién puede rendir, el bloqueo y el tablero.
- El recorrido del expediente nombra ya todos los eventos (antes faltaban Deshecho, Corregido,
  Respondido y Desde SharePoint).
- Probado sin tocar SharePoint: permisos, motivo corto, cerrado, dos veces, deshacer con y sin
  expediente, reasignar a un nombre inventado o al mismo.

**Aprobación**: con un anticipo de prueba en «Pendiente» o «Enviado a costos»: 1) Anular → queda
«Anulado» en PayControl y en SharePoint, sale la cuenta atrás; 2) Deshacer → vuelve a su estado; 3)
Reasignar a otro ejecutivo → cambia el Solicitante en SharePoint y el recorrido muestra
«Reasignado». Un ejecutivo sin rol de administrador no ve los botones.

## Fase 6 — Rendido parcial (punto 11)

Factura menor que el importe: lo rendido sigue su flujo y el resto queda pendiente, como si fueran
anticipos separados. Es el cambio de modelo más grande; se diseña aparte antes de programarlo.

Diseño del 27/09/2026 en [rendido-parcial.md](rendido-parcial.md).

## Fase 7 — Migración de anulados y aplicados, y retiro del origen (punto 2)

Ampliar la migración a «Anulado» y «Aplicado», y después retirar de la lista de trabajo todo lo
migrado. Va al final por ser lo único irreversible del lote, y con confirmación explícita antes
de borrar nada.

**Hecho** (28/09/2026; diseño en migracion-historico.md, 7.5)
- Se migran «Rendido a contabilidad», «Anulado» y «Aplicado». Una anulación de menos de 5 minutos
  —aún se puede deshacer— espera.
- **Desfases**: 271 copias tenían el origen modificado después de copiarse, fuera de PayControl
  (ni la migración ni la aplicación escribieron en ellos; casi todos el 27/09 entre las 14:00 y las
  18:00 de Lima). Se marcan DESFASE y «Migrar todo lo pendiente» las pone al día; no se retiran
  hasta estarlo.
- **Retiro del origen**: Administración → Histórico → «Retirar del origen», escribiendo RETIRAR.
  Uno a uno y contra SharePoint: la copia existe y su ID_Origen es el del anticipo, el origen no
  cambió desde la copia, y cada adjunto está en el histórico. Solo entonces va a la **papelera de
  reciclaje** (93 días). Lo que no cuadra no se retira y el lote dice por qué.
- En PayControl nada desaparece: la baja se ve como **archivado**, con expediente y documentos; los
  documentos se leen del histórico (antes el catálogo los habría desactivado). Si un elemento vuelve
  de la papelera, deja de estar archivado.
- Se retira la sonda temporal que relanzaba la copia completa en cada arranque.
- **Versiones vacías (28/09)**: al poner al día las desfasadas, 127 de 140 fallaban por tener el
  origen 6-7 versiones más que el histórico. Revisadas las 280 afectadas contra SharePoint: en 262
  las versiones posteriores a la copia **no cambian ningún dato**; 4 tienen cambios reales (VB2073,
  vuelta a «En revisión», se omite hasta que se cierre). Las vacías las crea cada día desde el 20/09
  a las 14:34 de Lima un proceso que recorre la lista por ID durante unas 3 horas con la cuenta de
  Fray Poma; no es PayControl (ninguna tarea suya corre a esa hora): es un flujo de Power Automate
  con recurrencia diaria. Por eso el desfase se decide por **contenido**, no por fecha: una copia
  cuyo origen solo tuvo versiones vacías está al día («AL_DIA», sin escribir nada), y al retirar
  solo se detiene lo que de verdad cambió.
- Probado sin retirar nada (papelera falsa, transacción revertida, lecturas reales): FFWD-PC0209
  verificado y archivado con sus 3 facturas apuntando al histórico; VB1033-11-25 detectado como
  desfasado contra SharePoint y no retirado.

**Aprobación**: 1) «Migrar todo lo pendiente» hasta que «Desfasados» y «Aún sin copiar» queden en 0;
2) escribir RETIRAR y retirar; 3) en SharePoint los retirados están en la papelera y no en la lista;
4) en PayControl siguen en Historial con «Ubicación: Histórico» y sus documentos se abren.
