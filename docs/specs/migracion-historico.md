# Spec — Migración de anticipos rendidos a `Historico_Anticipos`

| | |
|---|---|
| **Estado** | Versión 2, con las decisiones de la usuaria del 18/09/2026. Pendiente de aprobación final antes de implementar |
| **Metodología** | Spec-driven: cada fase tiene un entregable verificable y un criterio de aprobación; no se pasa a la siguiente sin aprobar la anterior |
| **Supuestos a comprobar** | 3, en el banco de prueba técnico (Fase 0B). Si alguno falla, se aplica el plan alternativo indicado |

---

## 1. Objetivo

**Mover** a la lista **`Historico_Anticipos`** todos los anticipos de la lista de trabajo cuyo
**Estado sea «Rendido a contabilidad»**: campos, **adjuntos** e **historial de versiones**,
conservando la trazabilidad de origen (ID, fechas y autores), sin migrar nunca un elemento dos veces
y con un **reporte** de lo migrado, lo omitido y lo fallido.

«Mover» se hace en dos tiempos, para no perder nada:

1. **Copiar** al histórico y verificar la copia (piloto primero, después todos).
2. **Retirar del origen** solo lo que se verificó, cuando la usuaria lo apruebe (Fase 5).

Una vez aprobado todo, **cada madrugada** se repite el ciclo con los anticipos que vayan llegando a
«Rendido a contabilidad».

## 2. Qué se midió antes de escribir esto (18/09/2026, solo lectura)

| Dato | Valor |
|---|---|
| Lista origen | «ANTICIPOS_Pruebas power apps» (`6dea9127-…`), sitio DPWPE-DATAINTEGRALES |
| Lista destino | «Historico_Anticipos» (`796f7cd4-97e6-4ce4-82a4-b04810810330`), mismo sitio |
| Elementos en origen | 4 613 |
| **Rendidos a contabilidad** | **3 121** |
| Rendidos con adjuntos | 3 105 (99,5 %); en las muestras, 2 y 3 archivos cada uno → **≈ 8 000–9 000 archivos** |
| Elementos en destino | 0 |
| Columnas | **Idénticas**: las 56 columnas del origen existen en el destino con el mismo nombre interno y tipo |
| Versionado | Activo en las dos, hasta 50 versiones por elemento. Una muestra (ID 2719) tiene 31 |
| Cuenta que opera | fpoma@pe.dpworld.com (credencial delegada del backend) |
| Permisos de esa cuenta | Control total en ambas listas |
| Rendidos con expediente de PayControl abierto | 128 (ver sección 10) |

**Duración estimada de la primera copia completa:** entre **8 y 15 horas** de trabajo continuo: unos
9 000 archivos y de 30 000 a 50 000 versiones reproducidas. La simulación (Fase 1) mide el número
exacto de versiones y archivos y da la cifra real. Por eso el proceso se **reanuda** donde quedó y
puede repartirse entre varias ejecuciones (manuales o nocturnas).

## 3. Alcance

**Incluye**
- Campos editables, columnas de persona (Aprobadores, Asignado_a) y adjuntos.
- **Historial de versiones**: cada versión del origen, con su fecha, su autor y sus cambios.
- Trazabilidad de origen: ID, Creado, Modificado, Creado por y Modificado por (sección 6).
- Lote piloto, migración completa bajo demanda, reintentos, ejecución nocturna y retiro del origen.
- Reporte por lote y por elemento, visible en Administración y exportable a CSV.

**No incluye**
- Otros estados distintos de «Rendido a contabilidad».
- El historial de versiones **de los adjuntos**: SharePoint no versiona los adjuntos de una lista;
  se copia el archivo tal como está hoy.

## 4. Requisitos funcionales

| Id | Requisito |
|---|---|
| RF-1 | Solo se migran elementos con Estado = «Rendido a contabilidad» **en el momento de migrarlos** (se relee el elemento justo antes). |
| RF-2 | **Un elemento nunca se migra dos veces.** Doble garantía: columna `ID_Origen` con valores únicos en SharePoint y tabla de control en Postgres con el ID de origen como clave (sección 7). |
| RF-3 | Orden por elemento: se reproduce el historial de versiones, luego se suben los adjuntos y al final se fijan Creado, Modificado y sus autores (sección 7.1). |
| RF-4 | **Historial de versiones**: el destino tiene las mismas versiones que el origen, en el mismo orden, con los mismos valores, la misma fecha y el mismo autor en cada una. |
| RF-5 | Cada adjunto se verifica tras subirlo (mismo nombre y tamaño). Un elemento solo cuenta como **completo** si todas sus versiones y todos sus adjuntos están verificados. |
| RF-6 | Un fallo en un elemento no detiene el lote: se registra y se sigue con el siguiente. |
| RF-7 | **Reintentos.** Lo que quede a medias o falle (elemento interrumpido, versión, adjunto o campo no migrado) se reintenta en la **siguiente ejecución** (nocturna o manual) y con el botón **«Reintentar fallidos»**. Se reanuda en el paso donde quedó, **sin volver a crear el elemento**. Tras 5 intentos fallidos el elemento pasa a «requiere revisión» y deja de reintentarse solo, pero sigue disponible en el botón manual. |
| RF-8 | **Lote piloto**: 10 elementos, **5 de los más antiguos y 5 entre recientes y de antigüedad media**, eligiendo dentro de cada grupo casos distintos (0, 1 y varios adjuntos; con y sin personas; nombres de archivo con tildes o espacios; muchas versiones). |
| RF-9 | **Simulación**: recorre lo pendiente sin escribir nada; cuenta versiones y adjuntos, estima la duración y reporta los problemas que ya se ven. |
| RF-10 | **Migrar todo**: botón que copia todo lo pendiente, en segundo plano, con progreso y botón Detener. |
| RF-11 | **Nocturna**: cada madrugada copia lo nuevo en «Rendido a contabilidad», reintenta lo pendiente y, cuando la Fase 5 esté aprobada, retira del origen lo verificado. Desactivada hasta aprobar el piloto. |
| RF-12 | **Reporte** por lote: migrados, omitidos (con motivo), fallidos, reintentados, versiones no migradas, campos no migrados, adjuntos no migrados, duplicados detectados, desfases. Exportable a CSV. |
| RF-13 | **Desfase**: si un elemento cambia en el origen después de copiado y antes de retirarlo, se reporta y **se le añaden al histórico las versiones nuevas** (el mismo elemento; no es una segunda migración). Solo se retira del origen un elemento cuya copia esté al día. |
| RF-14 | **Retiro del origen** (Fase 5): solo elementos `COMPLETO` y sin desfase. Se envían a la **papelera de reciclaje** del sitio, recuperables durante 93 días. |
| RF-15 | Solo administradores generales pueden lanzar la simulación, el piloto, la migración, los reintentos y el retiro, o detenerlos. Todo queda en `audit_log`. |

## 5. Requisitos no funcionales

- **SharePoint primero**, Postgres después: la tabla de control refleja lo que ya ocurrió.
- **Un hilo, un lote a la vez**, respetando los 429/503 de Microsoft (ya lo hace `GraphHttp`).
- **Ritmo configurable** entre elementos, para no competir con la Power App en horario laboral.
- El frontend no recibe identificadores ni URLs de Microsoft (informe de seguridad): el reporte
  muestra ID de origen, código de anticipo, estado y mensajes, no rutas de SharePoint.

## 6. Trazabilidad de origen

Primero se intenta **replicar los campos de sistema tal cual** en el destino (Created, Modified,
Author, Editor). Además, e independientemente de que eso funcione, se guardan en **columnas nuevas
del mismo tipo que el origen**. Así el dato original sobrevive aunque el sistema no lo acepte, o
aunque alguien edite después el elemento en el histórico.

| Dato de origen | Replicado en el campo de sistema | Columna nueva (mismo tipo) |
|---|---|---|
| **ID** | No se puede: SharePoint asigna el ID | **`ID_Origen`** — Número, indexada, **valores únicos** |
| **Creado** | Sí (supuesto S2) | `Creado_Origen` — Fecha y hora |
| **Modificado** | Sí (supuesto S2) | `Modificado_Origen` — Fecha y hora |
| **Creado por** | Sí, si la persona sigue en el sitio | `Creado_por_Origen` — Persona |
| **Modificado por** | Sí, con la misma condición | `Modificado_por_Origen` — Persona |

Más dos columnas de control de la migración:

| Columna | Tipo | Para qué |
|---|---|---|
| `Migrado_en` | Fecha y hora | Cuándo se completó la copia |
| `Lote_Migracion` | Texto | Lote que lo migró (p. ej. `PILOTO-2026-09-19-01`) |

Si una persona ya no existe en el sitio (dejó la empresa), la columna Persona no la acepta. En ese
caso queda vacía, se registra como incidencia y su nombre y correo quedan en el reporte.

## 7. Diseño

### 7.1 Flujo por elemento

```
releer origen ──► ¿sigue «Rendido a contabilidad»? ──no──► OMITIDO (estado cambió)
      │ sí
      ▼
¿ya existe en control o en destino (ID_Origen)? ──sí, COMPLETO──► OMITIDO (duplicado)
      │ no, o a medias → se retoma en el paso donde quedó
      ▼
1. versión 1 del origen  → crear elemento (+ ID_Origen)                    → VERSIONES n/N
2. versiones 2…N         → reproducir cada una con su fecha y su autor     → VERSIONES N/N
3. adjuntos              → descargar, subir, verificar nombre y tamaño     → ADJUNTOS OK | PARCIAL
4. cierre                → Created, Modified, Author, Editor del origen
                           + columnas de sección 6 + Migrado_en            → COMPLETO
```

Tras cada paso se guarda el avance en la tabla de control. Si el proceso se corta entre «crear en
SharePoint» y «guardar en Postgres», la siguiente ejecución encuentra el elemento filtrando por
`ID_Origen`, lo adopta y continúa desde el número de versiones que ya tiene.

### 7.2 Historial de versiones

- **Lectura**: `…/items(id)/versions` de la REST devuelve, por cada versión, el valor de todos los
  campos, su fecha (`Modified`) y su autor (`Editor`).
- **Reproducción**: se crea el elemento con los valores de la versión 1. Cada versión siguiente se
  aplica con `ValidateUpdateListItem`, con los valores de esa versión y **su fecha y autor**, de modo
  que SharePoint genera una versión nueva con los datos originales. La columna «Cambios» del
  historial la calcula SharePoint comparando versiones, así que sale igual que en el origen.
- **Adjuntos al final**: se suben después de reproducir todas las versiones, y el cierre (paso 4)
  deja la última versión con la fecha y el autor de la última del origen.

### 7.3 Banco de prueba técnico (Fase 0B) — resultados del 18/09/2026

Tres rondas, cada una sobre **un único elemento de prueba** en `Historico_Anticipos`, enviado
después a la papelera (IDs 1, 3 y 4). En la lista de trabajo solo se leyó.

| Id | Supuesto | Resultado |
|---|---|---|
| **S1** | `ValidateUpdateListItem` sin `bNewDocumentUpdate` crea una versión nueva con la fecha y el autor que se le pasan | ✅ **Confirmado.** Versión 2.0 con fecha 03/08/2025 y autor distinto de la cuenta del backend. Aceptados todos los tipos: número con decimales, sí/no, fecha, elección, persona y **persona múltiple** |
| **S2** | Con `bNewDocumentUpdate=true` se fijan Created/Modified/Author/Editor sin crear otra versión | ✅ **Confirmado.** La versión 1.0 quedó con la fecha y el autor originales, sin versión adicional |
| **S3** | Subir un adjunto crea una versión nueva | Sí la crea (fecha actual, cuenta del backend). **Se absorbe** sobrescribiendo esa versión con `bNewDocumentUpdate=true` y los datos de la última versión del origen. Solo se absorbe la última: la política de retención del sitio impide borrar las demás, así que quedan N + nº de adjuntos − 1 versiones (ver 7.3.1) |
| S4 | La columna única rechaza un segundo elemento con el mismo `ID_Origen` | ✅ «One or more fields with unique constraints already has the provided value» |

**Reglas que salen del banco y aplica la implementación**

1. **Formato de fecha**: el sitio está en **inglés de EE. UU. (1033) y en la zona del Pacífico
   (UTC-8, con horario de verano)**, no en la de Lima. `ValidateUpdateListItem` solo acepta fechas
   en ese idioma y esa zona, y **solo al minuto** (`M/d/yyyy h:mm a`); rechaza ISO y los segundos.
   La implementación lee la configuración regional del sitio al empezar cada lote y convierte cada
   fecha a esa zona.
2. **Precisión**: las fechas de sistema y las de cada versión quedan **al minuto**. La fecha exacta
   con segundos se conserva en `Creado_Origen` y `Modificado_Origen`, que se escriben por Graph al
   crear el elemento, en ISO. También `Creado_por_Origen` y `Modificado_por_Origen`, por LookupId,
   válido porque las dos listas son del mismo sitio.
3. **Todo o nada por llamada**: si un campo de `ValidateUpdateListItem` no se acepta, SharePoint no
   guarda **ninguno**. La implementación revisa la respuesta campo a campo; si hay rechazos, repite
   la llamada sin esos campos y los anota como «campos no migrados» de esa versión.
4. **Orden exacto de versiones** (N = versiones del origen):
   - N ≥ 2: crear (v1) → fijar v1 con `bNewDocumentUpdate=true` → reproducir v2…v(N-1) → subir
     adjuntos (SharePoint crea vN) → sobrescribir vN con los datos de la versión N del origen.
   - Sin adjuntos: se reproduce v2…vN normalmente.
   - N = 1 con adjuntos: quedan 2 versiones, dos veces la misma. Se reporta como incidencia
     informativa.
   - Cada adjunto subido deja una versión técnica que **no se puede retirar** (retención del sitio):
     se admite entre N y N + nº de adjuntos, y el exceso se anota como aviso (7.3.1).
5. **Límite de versiones**: el histórico guarda como máximo **50** versiones y hay rendidos con más
   (el 2719 tiene 120). Hay que **subir ese límite antes del piloto**, o se perderían las más
   antiguas. La simulación medirá el máximo real.

### 7.3.1 Lo que corrigió el piloto (19-20/09/2026)

El primer piloto (lote 3, 19/09, 11 min) copió los 10 anticipos y sus 27 adjuntos, pero marcó 8
como erróneos. Las sondas del 20/09 —un elemento de prueba creado y enviado a la papelera en cada
ronda— dieron tres causas, ninguna de ellas la que parecía:

| Síntoma | Causa real | Corrección |
|---|---|---|
| «no se migró Asignado_a (persona sin correo)» en 45 versiones | El campo iba **vacío**: SharePoint no lo omite, lo devuelve como `{"LookupId":-1,"LookupValue":"","Email":""}`, y la migración lo tomaba por una persona sin correo | `vacio()` reconoce `LookupId ≤ 0`; el campo se copia vacío y no se anota nada |
| «We couldn't find an exact match.» en 27 versiones (Aprobadores, Asignado_a, Editor, Author) | Se mandaba `[{'Key':'i:0#.f\|membership\|<correo>'}]`, y el correo del historial (`Luis.Ponce@dpworld.com`) **no es el claim** (`i:0#.f\|membership\|lponce@pe.dpworld.com`). De 26 personas del piloto, 4 ya no las resuelve el selector por ninguno de los dos | Se manda la **entidad completa del selector** con `IsResolved`, y el claim se obtiene del identificador de la persona en el sitio (`_api/web/getUserById(<LookupId>)`, memorizado), que no caduca aunque la persona cause baja |
| «Quedaron N versiones técnicas de los adjuntos» | El sitio tiene **política de retención**: `versions(id)/deleteObject()` responde «Versions of this item cannot be deleted because it is on hold or retention policy». Ninguna versión se puede borrar, nunca | Se deja de intentarlo. Las versiones admitidas pasan a ser **N … N + nº de adjuntos**; el exceso se anota como aviso, no como problema |

Descartado por medición, para que no se vuelva a intentar:

- Escribir personas con el identificador a secas (`"498"`, `"498;#"`) en `ValidateUpdateListItem`:
  **responde OK y no guarda nada**. Un OK de esa llamada no prueba que el valor se haya escrito;
  hay que releer.
- `[{'Key':'<LookupId>'}]`: «We couldn't find an exact match.».
- `MERGE` clásico sobre el elemento con `Created`, `AuthorId` o `EditorId`: responde OK y **no los
  aplica** (sí acepta personas por `…Id`, pero crea una versión por llamada).
- Graph con `AuthorLookupId` / `EditorLookupId`: 403, `read-only`. Graph sí acepta
  `<Columna>LookupId` para columnas de persona corrientes.

**Segundo piloto (lote 4, 20/09, 9 min)**, con los mismos 10 anticipos y tras enviar a la papelera
las copias del primero: **10 MIGRADO, 0 problemas**, 781 versiones y 27 adjuntos. La verificación
campo a campo contra el origen no encontró más diferencias que las tres conocidas y aceptadas:
fechas al minuto (la exacta queda en `Creado_Origen` / `Modificado_Origen`), campo de persona vacío
(`-1` en el origen, nada en el histórico) y `OData__UIVersionString`, por las versiones de los
adjuntos. `Author` y `Editor` coinciden con el origen **también cuando la persona ya causó baja**
(por ejemplo el 3447, creado por alguien que ya no está). Ritmo medido: **54 s por anticipo, 294 ms
por llamada → ~10,9 h** para los 3 148 pendientes (antes se estimaron 25,6 h).

### 7.4 Mapeo de campos

- **Se copian** todas las columnas editables salvo `ContentType` y `Attachments` (las gestiona
  SharePoint).
- **Personas**: `AprobadoresLookupId` (colección) y `Asignado_aLookupId`. Mismo sitio, así que el
  LookupId vale igual en las dos listas.
- **Elecciones** (`Estado`, `Status_aprob`, `Tipodeoperaci_x00f3_n`, `Sede`): se copia el texto. Si un
  valor antiguo ya no está entre las opciones, SharePoint lo rechaza: se reintenta esa versión sin
  ese campo y se anota como «campo no migrado».
- **Solo lectura** (`ID`, versión, cumplimiento…): no se escriben.

### 7.5 Retiro del origen y efecto en PayControl (Fase 5)

Borrar un anticipo de la lista de trabajo hoy hace que la sincronización **lo quite del espejo y
borre su expediente** (así se tratan las bajas). Antes de la Fase 5 se cambia eso:

- La tabla `anticipo` gana `historico_sp_id` y `archivado_en`. Una baja de un elemento que figura
  como migrado **no borra nada**: marca el anticipo como archivado.
- Historial, expediente y documentos siguen visibles en PayControl; los adjuntos se leen de
  `Historico_Anticipos` usando `historico_sp_id`.
- La Power App dejará de mostrar esos anticipos: esa es la intención de moverlos.

### 7.6 Datos en Postgres (Flyway V15)

- `migracion_lote`: id, tipo (`SIMULACION` / `PILOTO` / `COMPLETA` / `REINTENTO` / `NOCTURNA` /
  `RETIRO`), iniciado por, inicio, fin, estado, contadores, parámetros.
- `migracion_item`: **`origen_sp_id` clave primaria**, `historico_sp_id`, estado, versiones origen /
  copiadas, adjuntos origen / copiados, campos no migrados (json), adjuntos con error (json),
  intentos, último error, `origen_modificado` (para desfases), `retirado_en`, fechas.
- `anticipo`: `historico_sp_id`, `archivado_en` (sección 7.5).

### 7.7 Piezas de código

- `SharePointListClient` / `SharePointRestClient`: operaciones de elemento, versiones y adjuntos
  **parametrizadas por lista** (hoy están fijadas a la de anticipos), `validateUpdateListItem`,
  creación de columnas y envío a la papelera.
- `MigracionHistoricoService`: flujo 7.1, piloto, simulación, reintentos, desfases, retiro y
  cancelación.
- `SincronizacionService`: bajas de elementos migrados → archivar en vez de borrar (7.5).
- `SincronizacionProgramada`: tarea nocturna (propuesta **5:00 hora de Lima**, después de la
  reconciliación de las 3:30 y de los Integrales de las 4:30).
- Pestaña **Histórico** en Administración: simular, piloto, migrar todo, reintentar fallidos, retirar
  del origen, detener, lista de lotes, detalle con incidencias y descarga CSV.
- Configuración: `SP_LIST_HISTORICO`, `MIGRACION_HISTORICO_ENABLED` (nocturna, **false** hasta
  aprobar), `MIGRACION_RETIRO_ENABLED` (**false** hasta aprobar la Fase 5), `MIGRACION_HISTORICO_CRON`,
  `MIGRACION_PAUSA_MS`, `MIGRACION_MAX_INTENTOS` (5).

## 8. Plan por fases

| Fase | Entregable verificable | Quién | Criterio de aprobación |
|---|---|---|---|
| **0A. Preparación** | Las 7 columnas de la sección 6 en `Historico_Anticipos`; tablas V15; configuración | Yo, con tu visto bueno para crear columnas | Las columnas aparecen en la configuración de la lista con su tipo; `ID_Origen` marcada «valores únicos» |
| **0B. Banco técnico** | Resultado de S1, S2 y S3 sobre un elemento de prueba, que después se borra | Yo | Informe con cada supuesto confirmado o descartado y el plan alternativo aplicado si hace falta |
| **1. Simulación** | Botón «Simular» y su reporte | Tú lo pulsas | Cuenta ~3 121 pendientes, sus versiones y adjuntos, la duración estimada y los problemas previstos; el histórico sigue con 0 elementos |
| **2. Piloto** | Botón «Migrar lote piloto» (10 elementos) + reporte | Tú lo pulsas y revisas | En los 10: mismos campos, adjuntos (nombre y tamaño) e **historial de versiones** que el origen, con fechas y autores; `ID_Origen` correcto. Pulsarlo otra vez no crea ningún duplicado |
| **3. Copia completa** | Botón «Migrar todo lo pendiente», progreso, Detener, «Reintentar fallidos» | Tú lo pulsas | Migrados + omitidos + fallidos = pendientes iniciales; 0 duplicados; fallidos con motivo. Detener y relanzar retoma sin duplicar |
| **4. Nocturna (copia)** | Tarea de las 5:00 activada: copia nuevos y reintenta | Yo, tras aprobar la Fase 3 | Un anticipo rendido hoy aparece copiado mañana en un lote `NOCTURNA`; lo que falló ayer se reintentó |
| **5. Retiro del origen** | Cambio en la sincronización (7.5) + botón «Retirar del origen lo verificado» + retiro nocturno | Tú lo apruebas y lo pulsas | Los retirados están en la papelera de reciclaje; siguen visibles en PayControl (historial, expediente, adjuntos); ningún elemento con desfase o incompleto se retiró |

## 9. Riesgos

| Riesgo | Mitigación |
|---|---|
| Corte a mitad de un elemento | Avance por paso + adopción por `ID_Origen` + reintentos (RF-7) |
| Límites de Microsoft (429) | Un hilo, pausa configurable, reintentos de `GraphHttp` |
| Autor o editor que ya no existe en el sitio | Incidencia; nombre y correo en el reporte |
| Una versión con un valor de elección obsoleto | Reintento sin ese campo + «campo no migrado» |
| Adjunto con nombre problemático o muy grande | Adjunto fallido registrado; elemento `ADJUNTOS_PARCIAL`, reintentable |
| La Power App modifica un rendido ya copiado | Desfase: se añaden las versiones nuevas y no se retira hasta estar al día (RF-13) |
| Borrado por error en el retiro | Papelera de reciclaje (93 días) + solo se retira lo `COMPLETO` y sin desfase |
| Pérdida de conexión del servidor | En producción, DNS y red estables del servidor (ver nota) |

**Nota sobre la red.** Los fallos de conexión del 18/09 eran del contenedor del backend en el
equipo de desarrollo: una red compartida desde el celular cuyo DNS devolvía solo IPv6, sin salida
IPv6 dentro de Docker. **No afecta a los usuarios**: su navegador solo habla con PayControl y con
Firebase, y el sistema operativo resuelve bien IPv4/IPv6. Sí es una comprobación para el **servidor de
producción**: que su DNS resuelva IPv4 y tenga salida estable a Microsoft. Queda en la lista de
verificación de producción.

## 10. Decisiones (resueltas el 18/09/2026)

| Id | Decisión |
|---|---|
| **D1** | Migrar es **mover**. Primero se copia y verifica (piloto, luego todos) y después, revisado, se retira del origen (Fase 5). |
| **D2** | Los 128 rendidos con expediente abierto **se migran igual**. Si SharePoint dice «Rendido a contabilidad», el expediente debe estar cerrado. Es un desfase de PayControl que se corrige aparte (ver abajo). |
| **D3** | Sí: se replican Created/Modified/Author/Editor en los campos de sistema y, además, en columnas del mismo tipo. |
| **D4** | Como se mueve, un cambio posterior no debería ocurrir; si ocurre, se reporta y se añaden al histórico sus versiones nuevas antes de retirar el elemento. |
| **D5** | Piloto de 10: 5 de los más antiguos y 5 entre recientes y de antigüedad media. |

**Corrección asociada a D2.** Esos 128 expedientes siguen abiertos porque PayControl solo crea los
expedientes que faltan al sincronizar: si el Estado de un anticipo se cambia a «Rendido a
contabilidad» fuera de PayControl (en SharePoint o la Power App), su expediente no se entera. Se
corrige en la sincronización: al ver «Rendido a contabilidad» con un expediente abierto, se cierra
con un evento de actor `SISTEMA` («Cerrado en SharePoint»), dejando rastro en el historial.

## 11. Criterios de aceptación globales

1. `Historico_Anticipos` contiene exactamente un elemento por cada rendido migrado (comprobable
   agrupando por `ID_Origen`).
2. Cada elemento migrado tiene los mismos adjuntos (número, nombres y tamaños) y el mismo historial
   de versiones (número, valores, fechas y autores) que su origen, o la diferencia figura como
   incidencia.
3. Creado, Modificado y sus autores coinciden con el origen en los campos de sistema y en las
   columnas de la sección 6.
4. El reporte cuadra: pendientes = migrados + omitidos + fallidos.
5. La nocturna copia lo nuevo y reintenta lo pendiente sin intervención y sin duplicar.
6. Tras el retiro, nada se ha perdido: todo está en el histórico, en PayControl y en la papelera.
