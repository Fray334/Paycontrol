# HANDOFF

Estado del proyecto al 2026-09-09. Este documento existe porque no había ninguno: el
historial de git es un solo commit (`a983fae "paycontrol 9desetiembre"`), así que no hay
manera de reconstruir decisiones pasadas con `git log`/`blame`. La próxima persona que
retome esto debería actualizar este archivo en vez de depender solo del README o del
histórico de commits.

## Estado actual

**Backend** — verificado contra producción: migraciones (V1–V9), importación de 3 767
anticipos históricos, las tres credenciales Microsoft (Graph, SharePoint REST, Mail),
resolución de sitios, sincronización de catálogos y backfill desde Graph. **Cero pruebas
automatizadas** (`backend/src/test` no existe).

**Frontend** — todos los módulos de la tabla de estado del README están `listo`: acceso +
TOTP, selección de área, formulario de solicitud, historial, carga de facturas con
conciliación, panel de administración. No se verificó si tiene tests propios.

**Sincronización incremental** — implementada (tarea programada cada 5 min vía
`SincronizacionProgramada`/`ReconciliacionRunner`) pero `SYNC_ENABLED=${SYNC_ENABLED:false}`
por defecto en `application.yml`; no está confirmado que esté activa en producción.

## README desactualizado: módulo de expediente/documentos

Las migraciones más recientes (V8 `documentos`, V9 `expediente`) añaden un flujo documental
completo — Costos → Mesa de Partes → Contabilidad — que **no aparece en el README** (ni en
la tabla de API, ni en "Reglas de negocio portadas", ni en "Estado"). No es código a medias:
está construido de punta a punta.

- **Por qué existe**: SharePoint solo representa 3 estados de alto nivel del expediente
  ("Enviado a costos", "En revisión", "Rendido a contabilidad"); los estados intermedios
  (`EN_MESA_PARTES`, `OBSERVADO_POR_MESA`, `EN_CONTABILIDAD`, `OBSERVADO_POR_CONTABILIDAD`)
  solo pueden vivir en Postgres porque la columna Estado de SharePoint es compartida, de
  lista fija, y no tiene dónde guardar el motivo/autor/fecha de una devolución.
- **Backend**: `ExpedienteController`/`ExpedienteService` (endpoints
  `/api/v1/expedientes/*`) y `DocumentoController`/`DocumentoService` (endpoints
  `/api/v1/anticipos/{id}/documentos*`).
- **Frontend**: `Bandeja.tsx` está enganchado de punta a punta — llama a
  `/api/v1/expedientes/bandeja/{clave}` y a las acciones (`observar`, `devolver`,
  `enviar-a-mesa-de-partes`, `enviar-a-contabilidad`, `cerrar`), está ruteado desde
  `Principal.tsx`, y `NavegacionLateral.tsx` expone los módulos `costos`, `mesa-partes`,
  `contabilidad`.
- **Cómo aplicarlo**: si vas a describir el estado del proyecto o la API a alguien, el
  README solo no alcanza — hay que mencionar este módulo aparte. Actualizar el README para
  cubrirlo quedó pendiente como tarea separada (no se hizo en esta pasada).

## Decisiones de arquitectura vigentes

1. **SharePoint es la fuente de verdad**; Postgres es espejo + estado que SharePoint no
   puede guardar (bloqueos, justificaciones, apelaciones, auditoría, y ahora expediente).
2. **Sin dual-write**: siempre SharePoint primero, Postgres después; la dirección inversa la
   cubre solo la sincronización incremental, nunca una escritura directa desde una pasada de
   reconciliación. Razón: si una de las dos escrituras falla, ambos sistemas quedan
   discrepando sin que nadie se entere.
3. **El frontend nunca ve credenciales/URLs/IDs de Microsoft** — toda esa capa vive en
   `graph/` y jamás cruza al cliente. Responde directamente a hallazgos del informe de
   seguridad (ver tabla en README).
4. **`sp_user` con clave compuesta por sitio**: el `LookupId` de una persona es site-scoped,
   no person-scoped — la misma persona tiene un ID distinto en el sitio de anticipos que en
   el de cuentas bancarias. Mientras la clave fue solo el correo, sincronizar el segundo
   sitio pisaba al primero y `Asignado_a` terminaba apuntando a otra persona sin dar error.
5. **`persona_alias` / `IdentidadService`** resuelve login-email vs. claims-email; solo un
   alias **verificado** concede permisos. Razón concreta: al resolver los 42 ejecutivos
   contra Entra ID, la derivación automática por patrón falló en 4 casos (`mloza`→`mlozaa`,
   `avasquez`→`avasquezc`, `ltorres`→`ltorresd`, `mcruz`→`mcruzf`); confiar en el patrón
   sin verificar habría dado acceso cruzado a anticipos ajenos.
6. **Rendición**: la deuda se atribuye a la vez a quien registra (`Email_usuario`) y al
   ejecutivo a cuyo nombre se registra (`Solicitante`), nunca solo a uno. Razón: en el
   histórico, un solo operador registró 1 668 anticipos (44%) a nombre de 13 ejecutivos
   distintos. Amnistía vía `FECHA_CORTE_RENDICION` (2026-07-27) para no bloquear 38 de 44
   usuarios el primer día de activar la regla sobre el histórico.
7. **Credenciales Microsoft con rotación**: el valor válido vive en la tabla
   `ms_credential`, no en `.env`; el `.env` solo repuebla cuando su hash (`semilla_hash`)
   cambia. Razón: sembrar solo si la fila no existe hace que editar `.env` no sirva de nada;
   adoptar siempre lo del archivo pisaría el token ya rotado (el único válido) con uno
   caducado.
8. **Código de anticipo FFWW serializado con advisory lock** de Postgres, para evitar la
   condición de carrera del flujo Power Automate original (dos solicitudes simultáneas
   podían leer el mismo correlativo y duplicar códigos).

## Turnstile: exige las dos claves para desplegar

El CAPTCHA de Cloudflare quedó cableado en el frontend el 2026-09-09 (`frontend/src/api/turnstile.ts`).
Antes el backend ya lo validaba, pero el navegador **nunca enviaba la cabecera
`X-Turnstile-Token`**: la site key no se leía en ninguna parte y el widget no existía. El
control declarado como cobertura del hallazgo 5 del informe de seguridad no estaba operativo.

Consecuencia para cualquier despliegue: **hacen falta las dos claves del mismo widget**.

| Clave | Dónde | Si falta |
|---|---|---|
| `TURNSTILE_SECRET_KEY` | `.env` de la raíz (backend) | 500 al registrar: el backend prefiere fallar antes que dar por buena una protección inoperante |
| `VITE_TURNSTILE_SITE_KEY` | `frontend/.env` (entra al bundle, es pública) | 400 "Falta la verificación antibot": el navegador no manda la cabecera |

Para desarrollar sin cuenta de Cloudflare: `TURNSTILE_ENABLED=false` y site key vacía. El
widget es invisible salvo que Cloudflare pida interacción, y el token se pide fresco en cada
envío porque solo vale para uno y caduca en minutos.

**Dónde actúa, y dónde no.** Turnstile protege las dos escrituras que pasan por el backend
—registrar un anticipo y subir facturas— y **no el inicio de sesión**, porque el login no
toca el backend: el navegador habla directamente con Firebase
(`identitytoolkit.googleapis.com`), así que no hay dónde validar el token. Para proteger la
puerta de entrada la herramienta es **Firebase App Check**, no Turnstile. Hoy esa puerta la
cubren el dominio corporativo obligatorio, el correo verificado y el TOTP.

**Error `110200` del widget** significa dominio no autorizado para esa site key. Se arregla
en el panel de Cloudflare (widget → *Hostname Management*), no en el código. Comprobado que
`localhost` sí está autorizado: en `http://localhost:5173` el widget se dibuja sin error.

## Despliegue en contenedores

Añadido el 2026-09-09: `frontend/Dockerfile` (build con Node + nginx) y el servicio
`frontend` en `docker-compose.yml`. Antes solo existían `db` y `backend`, así que el bundle
no se construía en ningún sitio.

Tres decisiones que conviene no deshacer sin querer:

- **Las `VITE_*` van como argumentos de construcción, no de ejecución.** Vite las incrusta en
  el bundle al compilar. Compose las interpola desde el `.env` de la **raíz** (`frontend/.env`
  solo lo usa `npm run dev`), por eso están duplicadas en los dos archivos: son públicas, no
  secretos. El Dockerfile aborta el build si falta alguna de Firebase, porque un bundle sin
  esa configuración compila igual y falla mucho después, en el navegador y sin decir por qué.
- **La service account de Firebase se monta, no se copia a la imagen** (`./secrets:/app/secrets:ro`).
  Sin ese montaje el contenedor arrancaba en modo degradado rechazando todos los inicios de
  sesión, y desde fuera parecía que había levantado bien.
- **En `nginx.conf` el cacheo se ajusta con `expires`, nunca con `add_header`.** En nginx un
  `add_header` dentro de un `location` anula todos los heredados del `server`: con una sola
  línea de `Cache-Control` en `location = /index.html`, la página se quedaba sin CSP y sin el
  resto de cabeceras de seguridad, en silencio. Verificado: las cabeceras salen.

La CSP de la SPA vive en `frontend/nginx.conf` y permite exactamente tres orígenes externos:
`challenges.cloudflare.com` (Turnstile), `identitytoolkit.googleapis.com` y
`securetoken.googleapis.com` (Firebase Auth). Si se agrega inicio de sesión con Google o
Microsoft por ventana emergente, habrá que ampliarla.

Verificado de punta a punta en el Codespace: la imagen construye, la SPA se sirve con su
fallback de rutas, las cabeceras salen, la CSP no rompe nada (login renderizado sin una sola
violación), el backend lee la service account, Flyway aplica las 9 migraciones contra `db`
(30 tablas, esquema en v9) y una petición `/api` cruza nginx hasta el backend devolviendo el
mismo 401 que el backend directo.

> **Si Compose falla con timeouts de red en un Codespace**, la causa no está en este
> repositorio. El entorno trae un firewall en el backend *legacy* de iptables con
> `-P FORWARD DROP` cuyas únicas reglas ACCEPT son para `docker0`; Docker moderno escribe las
> suyas en el backend *nft*, pero la política legacy se sigue aplicando y descarta el tráfico
> de las redes que crea Compose (`br-xxxx`). Se destapa como `SocketTimeoutException` contra
> `db`, con el DNS resolviendo bien, que despista bastante. Se arregla en memoria, sin
> reconstruir nada:
>
> ```bash
> sudo iptables-legacy -I FORWARD 1 -i br-+ -j ACCEPT
> sudo iptables-legacy -I FORWARD 2 -o br-+ -j ACCEPT
> ```
>
> No sobrevive a un reinicio del Codespace, así que hay que repetirlo.

## `VITE_API_URL` debe ir vacío salvo que backend y navegador compartan máquina

Vacío significa que el navegador usa rutas relativas (`/api/...`) y quien reenvía al backend
es **Vite** en desarrollo o **nginx** en producción, que sí corren junto al backend. Es la
única configuración que funciona en Codespaces, en un contenedor de desarrollo o tras
cualquier reenvío de puertos.

Con `VITE_API_URL=http://localhost:8080` el navegador intenta alcanzar **su propio**
localhost, no el de la máquina donde vive el backend. El síntoma engaña: el inicio de sesión
funciona —Firebase habla directamente con Google, sin pasar por el backend— y sólo entonces
aparece "No se pudo contactar con el servidor". Parece que el backend está caído cuando en
realidad nunca se le llamó.

## CORS: hace falta aunque el frontend sea del mismo origen

`CORS_ALLOWED_ORIGINS` **debe incluir la URL pública desde la que se abre la aplicación**,
incluso sirviendo la SPA y la API bajo el mismo origen detrás de nginx. Es contraintuitivo y
cuesta un rato entenderlo:

> El navegador no envía la cabecera `Origin` en peticiones GET del mismo origen, pero **sí la
> envía en todo POST, PUT y DELETE**, aunque sean del mismo origen (estándar Fetch). Si ese
> origen no está en la lista blanca, Spring Security responde `403 Invalid CORS request`.

El síntoma es desconcertante: **los GET funcionan y solo fallan las escrituras**. Parece un
problema de permisos —el mensaje que ve el usuario es "No tiene permisos para esta
operación"— y se pierde mucho tiempo buscando en el rol, en la tabla `admin_general` o en
Turnstile. Se distingue mirando el cuerpo de la respuesta: son 20 bytes de texto plano
(`Invalid CORS request`), no el JSON `sin_permiso` del backend.

Al desplegar hay que añadir el dominio de producción a esa variable, o **ninguna escritura
funcionará** aunque el inicio de sesión y todas las pantallas de lectura vayan bien.

El origen se compara entero, **esquema incluido**: `http://localhost:8081` y
`https://localhost:8081` son orígenes distintos. El reenvío de puertos de VS Code y de
Codespaces sirve por HTTPS aunque el contenedor escuche en texto plano, así que hay que
listar la variante `https://` o se cae exactamente en el mismo 403. Para diagnosticarlo,
`frontend/nginx.conf` registra `origin="$http_origin"` y `$upstream_status` en cada línea de
acceso: eso dice de un vistazo qué origen llegó de verdad y si el código lo generó nginx o
la aplicación.

## El ofuscador rompe las llamadas opcionales `?.()`

**No use `?.()` en `frontend/src`.** El ofuscador de producción
(`vite-plugin-javascript-obfuscator` con `controlFlowFlattening`) convierte una llamada
opcional en una llamada **incondicional**: `detalleDe?.(r)` acaba siendo
`D.nNHZv(detalleDe, r)` con `nNHZv: function(A,B){return A(B)}`. Cuando el valor es
`undefined`, en lugar de cortocircuitar ejecuta `undefined(r)` y revienta con
`TypeError: A is not a function`.

Encontrado el 2026-09-10: el formulario de solicitud se caía al desplegar el campo
**Cliente**, el único uso de `BuscadorCatalogo` que no pasa `detalleDe` (beneficiarios sí lo
pasa, y por eso ese funcionaba). Había exactamente dos `?.()` en el frontend y los dos están
sustituidos por comprobaciones explícitas — el segundo era el botón "Volver" de la propia
pantalla de error.

Lo que hace este fallo tan traicionero:

> **Sólo existe en el bundle de producción.** `npm run dev` no ofusca, así que en desarrollo
> todo funciona. Y hasta que se añadió `frontend/Dockerfile` **nadie había construido nunca el
> bundle de producción de esta aplicación**, así que el ofuscador jamás se había ejecutado
> sobre este código. La tabla del README que da el frontend por "listo" se refiere a lo
> probado en modo desarrollo.

De ahí la regla práctica: ante un fallo que sólo aparece en el contenedor, compararlo primero
con `npm run dev`. Si en desarrollo no ocurre, sospechar del ofuscador antes que de la lógica.

**`controlFlowFlattening` quedó desactivado** en `vite.config.ts` el 2026-09-10: es la
transformación que reescribe las llamadas, y era la única capaz de cambiar la semántica del
programa. El resto se conserva y la cobertura no baja — comprobado sobre el bundle: el array
de cadenas sigue ahí y los identificadores siguen renombrados (`BuscadorCatalogo`,
`obtenerTokenTurnstile` ya no aparecen). Los nombres de props (`detalleDe`, `soloDelCatalogo`)
sí son visibles, pero también lo eran antes: son claves de objeto que ninguna opción tocaba.
El bundle además bajó de 407 KB a 360 KB.

## Reconciliación de alias de identidad

`IdentidadService.resolverAlias()` retira ahora los alias **sin verificar** que ya no
corresponden a ningún ejecutivo activo. Antes, dar de baja a alguien lo dejaba para siempre en
la pantalla de identidad: el contador de la sincronización decía "0 pendientes" —porque cuenta
ejecutivos sin correo— mientras la lista seguía mostrando gente cesada.

Sólo se borran los no verificados, y es deliberado: un alias **verificado** sigue haciendo
falta tras la baja, porque el nombre de esa persona está en anticipos históricos y el cruce
entre su correo de acceso y el de SharePoint es lo que permite atribuir su deuda. Uno sin
verificar no concede ningún permiso — es una deducción pendiente de confirmar, y de quien ya
no está no hay nada que confirmar. Como en las demás reconciliaciones, no se toca nada si la
pasada no vio ningún ejecutivo.

## Qué quedó a medias / pendiente

1. **README no cubre el módulo de expediente/documentos** (ver sección arriba) — acción
   separada, no ejecutada todavía.
2. **Cero pruebas automatizadas** en backend; no confirmado en frontend.
3. **`SYNC_ENABLED=false` por defecto** — confirmar si está activo en producción real.
4. No se auditaron en esta pasada las reglas de permisos completas del módulo de expediente
   (quién puede mover un expediente entre Costos/Mesa de Partes/Contabilidad).
5. Turnstile: verificado que la secret key es válida contra Cloudflare, que la site key es
   real y que `localhost` está registrado en el widget. Falta resolver el reto a mano en un
   navegador con sesión iniciada — Cloudflare bloquea los navegadores automatizados, que es
   justo lo que debe hacer. Falta también registrar el dominio de producción en el widget.
6. La protección anti-spoofing de IP en `nginx.conf` (sobrescribir `X-Forwarded-For`,
   descartar `CF-Connecting-IP`) está puesta y razonada, pero no observada: los 401 del filtro
   de autenticación no dejan rastro en `audit_log`, así que no había dónde mirar la IP
   registrada.

## El expediente se siembra desde el espejo

`ExpedienteService.sembrarDesdeEspejo()` crea el expediente de los anticipos que ya venían con
estado desde SharePoint, y se llama al final de la sincronización incremental y del backfill.

Hacía falta porque el expediente sólo nacía cuando la rendición pasaba por PayControl: el
2026-09-10 había **162 anticipos en "Enviado a costos" y cero expedientes**, así que Costos
abría su bandeja y la veía vacía mientras el trabajo estaba ahí. La primera pasada sembró
3 216 (2 947 `CERRADO`, 162 `EN_COSTOS`, 107 `OBSERVADO_POR_COSTOS`).

Dos reglas que no conviene tocar:

- **Sólo rellena los que faltan; jamás modifica uno existente.** Es lo que hace seguro llamarlo
  en cada pasada: los estados intermedios (`EN_MESA_PARTES` y compañía) no existen en
  SharePoint, así que derivarlos de su columna Estado los destruiría.
- **Cada expediente sembrado estrena su historial** con un evento `ENVIO` de actor `SISTEMA`.
  Sin él la línea de tiempo saldría vacía y no habría forma de distinguir un expediente
  importado de uno que nadie ha movido.

## Envío de anticipo: el Integral va en segundo plano

Medido el 2026-09-14 con la línea `Tiempos del envio (ms)` que deja `SolicitudService`:

```
total 10 003   integral 7 682   alta 1 258   actualizacion 957   el resto ≈ 100
```

El 77 % era **un solo `MATCH`** contra la columna O entera del libro del cubo (`Impo!O:O`), sin
sesión de libro. Dos cambios:

- **`IntegralEnSegundoPlano`**: el alta responde con código y aprobadores, y el Integral se busca
  después. Escribe SharePoint primero y el espejo después; arranca sólo cuando el alta está
  confirmada en base de datos; conserva el identificador de petición en el log. Deja su propia
  línea: `Integral en segundo plano (ms): anticipo=… busqueda=… escritura=…`. **Consecuencia
  visible**: la pantalla de confirmación ya no muestra el Integral. El correo no lo usaba.
- **`ExcelIntegralClient`**: reutiliza una sesión de libro no persistente (4 min, deslizante) y
  acota el `MATCH` a las filas usadas empezando en la fila 1 — así la posición sigue siendo el
  número de fila real. Si no encuentra la referencia con un tope cacheado, vuelve a medir el rango
  y reintenta si el libro creció: sin eso, un BL recién añadido al Excel se perdería durante 10
  minutos. Si la sesión o el rango fallan, cae al modo anterior.

Lo que se pierde en un reinicio: una búsqueda en curso. El apagado ordenado espera hasta 30 s; un
apagado brusco deja ese anticipo sin Integral hasta que alguien lo complete en SharePoint.

### Integral: BK numérico, las dos referencias y verificación de fila (2026-09-14)

Una sonda de solo lectura dentro del backend (ya retirada) midió el libro del cubo:

- En **Expo**, la columna O ("Documento") guarda los BK numéricos **como número**
  (`valueTypes=Double`). `MATCH` con el texto `"34311873"` da `#N/A`; con el número 34311873
  encuentra la fila 54593 → `E26-489683`. Por eso el anticipo 5477 salió sin Integral.
- El anticipo 5474 (`PRUEBA-OMITIR` → `Integral`) **no fue un fallo**: la usuaria añadió a
  propósito una fila de prueba al cubo con esos valores y luego la quitó; por eso la sonda ya no
  la encontró.

Cambios: se buscan **las dos referencias** (primero la del tipo de operación: BK/Expo en
exportación, BL/Impo en el resto; luego la otra referencia y la otra hoja); una referencia sólo de
dígitos se busca como texto y como número; la fila 1 se rechaza y la fila encontrada se relee
(`C{fila}:O{fila}`) para aceptar el Integral sólo si la columna O contiene de verdad la
referencia. El log dice con qué referencia y en qué hoja apareció.

Pendiente de datos: 5474 conserva `Integral` y 5477 sigue vacío en SharePoint y en el espejo;
no se tocaron sin permiso. 5465–5470 tampoco tienen Integral.

## Sede (columna de elección, 2026-09-14)

Nombre interno `Sede`, opciones `CLL`/`PAI`, no obligatoria en SharePoint. En PayControl es
**obligatoria** al registrar (la Power App puede seguir creando anticipos sin ella). La lista vive
sólo en `Sedes.OPCIONES` y el formulario la pide a `/api/v1/catalogos/opciones`. Espejo:
`anticipo.sede` (V13, sin CHECK a propósito). La sincronización la actualiza también en filas
existentes. Filtro y dato en las tres bandejas y en el historial.

## Integral: varios BL/BK, índice en memoria del cubo (2026-09-14)

- **`ReferenciasDocumento`** separa Referencia y REFERENCIA_BK en documentos: por espacios, comas,
  `;`, " - "; `/` y `-` se parten solo si cada trozo tiene ≥ 6 caracteres (si no, el guion es
  parte del documento: `074-45871685`, `372-26-02692-372015`, `A2796/2026`); cuando se parte, el
  valor entero queda de respaldo. Ignora palabras sin dígitos, "No aplica" y líneas de budget.
  Variante sin prefijo: `COSU6505538830` → `6505538830`, `ONEYLIMG16357900` → `LIMG16357900`.
  No modifica SharePoint: solo decide qué buscar.
- **`ExcelIntegralClient`** ya no hace `MATCH`: lee las columnas O (documento), C (Integral) y
  D (Estado) de Expo e Impo por tramos de 20 000 filas (84 978 filas en ~10 s) y busca en memoria
  (< 1 ms). Números y texto se normalizan igual. **Filas "Cancelado" se ignoran**; entre las demás
  gana "Activo" y, a igual estado, la más reciente (PER8770050A: E25-450795 cancelado vs
  E25-450833 activo). Caduca a los 30 min; si falta algo y tiene > 2 min, se relee.
- **`BuscadorIntegral`** busca cada documento en las dos hojas (primero la del tipo de operación)
  y une los Integrales con " - " (máx. 255). Verificado contra el cubo real: `34311873 -
  1110141441 - ZIMULMA00022459` → E26-489683 - I26-488184 - E26-489823.
- **No están en el cubo** (búsqueda por "contiene" en ambas hojas): LIMG16357900, 45871685,
  SNZAS26G0109, MEDURU217903, EBKG14847827, HLCULI3251005782. Probablemente viven en el libro
  alternativo del flujo original: `INTEGRAL_FALLBACK_DRIVE_ID`/`ITEM_ID` siguen vacíos.

## Volver a buscar Integral (Administración → Sincronización)

`RebusquedaIntegralService`, `GET|POST /api/v1/admin/integral/rebusqueda`, `POST …/cancelar` y
el probador de solo lectura `GET /api/v1/admin/integral/probar?bl=&bk=&exportacion=`. Relee el
cubo, toma la lista de anticipos **de SharePoint** (no del espejo) y procesa los no anulados con
menos Integrales que documentos, de más reciente a más antiguo. **Solo añade**: conserva los
Integrales existentes, agrega los nuevos; un texto sin Integrales ("SIN INTEGRAL") se sustituye.
Relee cada elemento antes de escribir y no toca los que cambiaron. SharePoint → espejo, auditado
(`INTEGRAL_REBUSCADO` con anterior y nuevo). Estado en memoria: un reinicio lo pierde.

## Beneficiarios y clientes (módulo visible para todos)

`AltaCatalogoService`, `POST /api/v1/catalogos/beneficiarios` (razón social + RUC de 11 dígitos) y
`POST /api/v1/catalogos/clientes`. Escribe en LISTA DE CUENTAS BANCARIAS en el primer elemento con
esas columnas vacías después del último ocupado (Title+field_1, o Cliente_4), o crea uno. Rechaza
duplicados por razón social, RUC o cliente. Inserta en el espejo al momento. `synchronized`: vale
con una sola instancia del backend. La lista completa se relee sola cada 15 min
(`paycontrol.sync.intervalo-catalogos-ms`, requiere `SYNC_ENABLED=true`).

## Turnstile en desarrollo: la site key también está en el `.env` de la raíz

Compose toma `VITE_TURNSTILE_SITE_KEY` del `.env` **de la raíz** como argumento de construcción;
`frontend/.env` sólo lo usa `npm run dev`. Vaciar sólo el segundo y reconstruir la imagen volvió a
meter la clave real en el bundle y el formulario mostró "La verificación antibot falló". El 2026-09-14
se dejó vacía también en la raíz, con la línea original comentada para restaurarla en producción.

## Rendición: comentario opcional y observaciones sin repetir

- **Comentario de quien rinde** (hasta 1 000 caracteres): se guarda en `envio_factura.comentario`
  (V12) para sobrevivir a la confirmación, y al completar pasa a ser el comentario del evento
  `ENVIO` o `SUBSANACION` del expediente. No se escribe en SharePoint.
- **Observaciones**: al volver a rendir se retiran las lecturas anteriores de PayControl —formato
  actual y antiguo— y se añade la nueva. Las líneas escritas a mano se conservan.

## Bandejas: filtros como el historial, y persistentes

Buscar, tipo de operación, área, solicitante y fechas, con el componente `Desplegable`
compartido. Se guardan por bandeja en `sessionStorage`: sobreviven a cambiar de módulo, pero no a
cerrar la pestaña, para que filtros olvidados no escondan expedientes al día siguiente.

## 2026-09-14 (tarde): correcciones tras la prueba de la usuaria

- **`Invalid character '=' for QUERY_PARAM`**: `listarAnticiposConCampos`, `listarCuentasConCampos` y
  `valoresDeColumna` ponían `fields($select=...)` sin codificar en una URL construida con
  `build(true)`. Rompía «Volver a buscar Integral» y el alta de beneficiarios/clientes (500
  `error_interno`). Ahora pasan por `codificar()`. Lección: toda URL con `build(true)` necesita los
  valores de consulta ya codificados; las pruebas con sonda no lo detectaron porque no usaban esos
  métodos.
- **Sincronización fiel**: el `ON CONFLICT` del upsert de anticipos actualiza ya todas las columnas
  que vienen de SharePoint (BL, BK, beneficiario, RUC, importe, moneda, solicitante, cliente,
  áreas, sede…). Antes sólo las del proceso de aprobación/rendición. Decisión de la usuaria.
- **Integrales cada noche**: `SincronizacionProgramada.buscarIntegralesFaltantes`, 4:30 hora de
  Lima (`paycontrol.sync.cron-integrales`), actor `SISTEMA (programada)`. Se omite si ya hay una
  pasada en curso. La reconciliación pasó a 3:30 **hora de Lima**: el contenedor corre en UTC y
  sin `zone` se ejecutaba a las 22:30 de Lima.
- **Libro alternativo del cubo**: CUBO PAITA 1.xlsx (DPWPE-DATAINTEGRALES → Documents → 05
  Documentación SLI → 03 Activos → PAITA), misma estructura (Expo 68 715 filas, Impo 4 158).
  `INTEGRAL_FALLBACK_DRIVE_ID`/`ITEM_ID` en `.env`, resueltos con `/shares/{u!…}/driveItem`. Si el
  alternativo falla al leerse, se sigue con el principal y la última lectura buena del alternativo.
  El orden sigue siendo principal → alternativo; no se prioriza por Sede (un documento en ambos
  cubos con Integral distinto no se ha visto).

## 2026-09-14 (tarde, 2): clientes con RUC, formulario que no se pierde, Docker dañado

- **Alta de cliente**: pide razón social + RUC y escribe en Cliente_4 `RUC - RAZÓN SOCIAL`, la
  forma más repetida entre los clientes que ya traen RUC (26 de 101). Duplicado si algún cliente
  activo contiene el RUC o coincide la razón social.
- **Formulario conservado**: `Principal` deja `FormularioSolicitud` montado y oculto (`hidden`)
  al cambiar de módulo, fuera de la `BarreraDeError` con `key={modulo}`. «Nueva solicitud» en la
  barra vuelve al formulario a medias; para empezar otro, «Cancelar». Enlace «¿No está en la
  lista? Registrarlo» bajo Beneficiario y Cliente.
- **`BuscadorCatalogo`** vuelve a consultar al enfocar el campo y al volver a la pestaña
  (`focus`/`visibilitychange`). Antes seguía con los resultados viejos y había que recargar.
- **Catálogos sueltos (clientes, líneas de budget, …)**: la sincronización nunca retiraba nada y
  `ON CONFLICT DO NOTHING` no reactivaba; un cliente borrado en SharePoint seguía en el
  formulario. Ahora se reactivan y se retiran por tipo, con la salvaguarda de no tocar un tipo del
  que la pasada no vio ningún valor.
- **Pasada de Integrales de prueba**: `PAYCONTROL_SYNC_CRON_INTEGRALES=0 0 14 * * *` en `.env`
  (TEMPORAL). Al confirmarla, borrar la línea: el valor por defecto es 4:30.
- **Docker dañado tras reiniciar el Codespace**: «RWLayer … unexpectedly nil» e imágenes de
  pocos kB. Recuperación sin perder datos (la base vive en el volumen `paycontrol_paycontrol-db-data`):
  `docker rm -f` de los tres contenedores, `docker rmi -f` de las imágenes propias,
  `docker builder prune -af`, `docker compose build && docker compose up -d`. Disco al 83 %.

## 2026-09-15: el Codespace daña Docker en cada suspensión

Segunda vez seguida: al reanudar, los contenedores quedan en `Exited (255)` y `start`/`up`
fallan con «RWLayer … unexpectedly nil» o «rw layer snapshot not found». Esta vez las imágenes
estaban sanas y sólo el contenedor de `db` estaba roto: bastó `docker rm -f paycontrol-db` y
`docker compose up -d --no-build`. Si también fallan las imágenes, ver la receta del 14 de
septiembre (rebuild). La base de datos vive en un volumen y no se pierde en ningún caso.
Consecuencia: la pasada de Integrales de las 4:30 no corre con el Codespace suspendido. Para
verla en vivo se adelantó temporalmente con `PAYCONTROL_SYNC_CRON_INTEGRALES=0 15 9 * * *` en
`.env`; hay que borrarla después. Disco al 91 %.

## 2026-09-15: buscadores por subcadena, catálogos incrementales, deshacer en 5 min

- **F4 aprobada en vivo** (9:15, cron temporal ya retirado): 1 436 candidatos en 56 s, 7 Integrales
  nuevos. Cada pasada vuelve a buscar todos los candidatos; es rápida porque el índice del cubo
  está en memoria (lo lento es leer ~158 000 filas).
- **Búsqueda**: V14 añade `anticipo.texto_busqueda` (columna generada: todos los campos en
  minúsculas y sin tildes con `translate`, porque `unaccent` no es inmutable) con índice GIN
  `pg_trgm`. `BusquedaTexto` (repo) parte lo escrito en palabras (máx. 8), escapa `%`/`_` y exige
  que aparezcan todas por `LIKE`. Historial la usa y ordena primero las coincidencias de código o
  número; catálogos de beneficiario y cliente usan la misma utilidad sobre sus columnas; las
  bandejas hacen lo mismo en el navegador. Ensayado con ROLLBACK: «5012» encuentra VB5012-08-26
  en 2 ms usando el índice.
- **Catálogos incrementales**: `SharePointListClient.deltaCuentas` + `SincronizacionService.
  revisarCambiosEnCuentas` / `confirmarDeltaCuentas`. Cada 5 min (`intervalo-catalogos-ms`) se
  pregunta a SharePoint; sólo si hay cambios se hace la relectura completa (`sincronizarEjecutivos`,
  ~17 s: ~10 s de lista y ~7,5 s de alias). Se relee entera y no por elemento porque una fila
  mezcla catálogos independientes y retirar valores exige ver la lista completa. El enlace
  incremental se guarda sólo si la relectura termina bien.
- **Usuarios de sitio** programado cada 10 min (`intervalo-usuarios-ms`).
- **Deshacer** en bandejas: `MINUTOS_PARA_DESHACER` = 5 (antes 15).
- **Puerto 8081 público** en el Codespace por el 404 del túnel de GitHub; la API sigue exigiendo
  sesión de Firebase. Volver a privado cuando la usuaria lo pida:
  `gh codespace ports visibility 8081:private -c $CODESPACE_NAME`.

## Antes de producción: lista de verificación

Nada de esto está hecho. Es lo que hay que cerrar y **probar de verdad** antes de desplegar,
no sólo configurar.

**Bloqueantes de configuración**

- [ ] **Turnstile de vuelta, y son DOS variables.** Desactivado el 2026-09-10 para poder probar
      los flujos, porque el widget devolvía error `110200` (dominio no autorizado). Es la
      cobertura del hallazgo 5 del informe de seguridad, así que **no puede quedarse apagado**.
      Hay que restaurar las dos mitades o no sirve de nada:
      - `TURNSTILE_ENABLED=true` en el `.env` de la raíz (validación en el backend).
      - `VITE_TURNSTILE_SITE_KEY=0x4AAAAAAD_Xf--UxN8mteza` en `frontend/.env`, **y reconstruir
        la imagen**, porque se hornea al compilar.

      Apagar sólo la primera no basta: el navegador sigue pidiendo el reto y el error de
      Cloudflare corta el envío antes de que la petición llegue al servidor. Apagar sólo la
      segunda es peor — el backend rechazaría cada escritura con 400.

      Después: registrar el dominio de producción en el panel de Cloudflare
      (*Hostname Management*) y comprobar **a mano** que un envío real pasa el reto. Cloudflare
      bloquea los navegadores automatizados, así que esta prueba no se puede automatizar.
- [ ] **`CORS_ALLOWED_ORIGINS`** con el dominio de producción y su esquema correcto. Si falta,
      el login y todas las lecturas funcionan y **ninguna escritura**.
- [ ] **`VITE_TURNSTILE_SITE_KEY` y las cuatro de Firebase presentes al construir la imagen**,
      no al ejecutarla.
- [ ] **`INTEGRAL_FALLBACK_DRIVE_ID` / `INTEGRAL_FALLBACK_ITEM_ID`** están vacías. El código lo
      tolera sin fallar (`ExcelIntegralClient` devuelve vacío), pero entonces sólo se consulta
      el libro principal: las referencias que vivan en el alternativo no se resolverán y el
      campo Integral saldrá en blanco sin decir por qué. `INTEGRAL_ENABLED=true` desde el
      2026-09-10, así que conviene decidir si ese segundo libro hace falta.
- [ ] **`SP_CUENTAS_SITE_ID`** vacía. No es un problema —se deriva de `SP_CUENTAS_WEB_URL`—
      pero conviene fijarla explícitamente para no depender de una resolución en caliente.

**QA funcional pendiente** (ninguno de estos flujos se ha probado de extremo a extremo)

- [ ] Registrar un anticipo completo y comprobar que llega a SharePoint con el código correcto,
      la cadena de aprobadores y el Integral resuelto.
- [ ] Subir facturas y verificar la conciliación: importe que cuadra, importe que no cuadra
      (debe pedir confirmación explícita) y BL/BK que no coincide.
- [ ] Justificación, apelación y desbloqueo por rendición.
- [ ] El flujo documental completo: Costos → Mesa de Partes → Contabilidad, con devoluciones.
- [ ] Comprobar los tres roles: solicitante, administrador de área y administrador general.
- [ ] **Repetir lo anterior contra el bundle de producción (puerto 8081), no sólo en
      desarrollo.** El fallo del campo Cliente sólo existía ahí; puede haber más.

## Siguiente paso sugerido

Decidir prioridad entre: actualizar el README para cubrir expediente/documentos, o abordar
la ausencia de tests automatizados. Ninguna de las dos se empezó todavía.
