# PayControl

Reimplementación de la Power App *Solicitudes de anticipo* como aplicación propia, con
backend Java y frontend web.

SharePoint sigue siendo la **fuente de verdad** del anticipo, porque la Power App de
aprobación continúa escribiendo sobre esa misma lista. Postgres mantiene un espejo
completo para búsquedas rápidas y guarda el estado que SharePoint no puede representar:
bloqueos, justificaciones, apelaciones y auditoría.

---

## Arquitectura

```
Navegador (React)
   │  Authorization: Bearer <ID token de Firebase>
   │  X-Turnstile-Token
   ▼
Backend (Spring Boot)                      ← único que conoce las credenciales de Microsoft
   ├── verifica identidad, lista de acceso y MFA
   ├── valida entradas con lista blanca
   ├── aplica reglas de negocio
   ├── audita
   ▼
   ├──▶ Microsoft Graph      alta y edición de items, Excel del cubo, envío de correo
   ├──▶ SharePoint REST      adjuntos y resolución de personas
   ├──▶ Gemini               lectura de facturas
   └──▶ PostgreSQL           espejo, catálogos, bloqueos, auditoría
```

El frontend **nunca** ve una URL de Microsoft, un token ni un identificador de lista.
Esto responde de forma directa a los hallazgos 2, 4 y 5 del informe de seguridad.

---

## Cómo se cubre el informe de seguridad

| Hallazgo | Cómo se resuelve | Dónde |
|---|---|---|
| 1. Formulario expuesto al público | Toda ruta exige autenticación salvo `/actuator/health` | `SecurityConfig` |
| 2. Sin autenticación al enviar | ID token verificado criptográficamente + lista de acceso + MFA + correo verificado | `AuthTokenFilter`, `FirebaseTokenVerifier` |
| 3. Inyección de código | Validación con lista blanca por campo, valores de catálogo contrastados en BD, escape de HTML en correos, saneado del nombre de archivo, consultas parametrizadas | `SolicitudAnticipoRequest`, `SolicitudService`, `CorreoService`, `SharePointRestClient` |
| 4. Endpoint y firma en el HTML | El cliente solo conoce el backend propio; las credenciales viven en `.env` | Toda la capa `graph/` |
| 5. Sin controles antifraude | Turnstile en operaciones sensibles, límite por IP y por usuario, idempotencia | `TurnstileVerifier`, `RateLimitFilter` |
| Rotación de credenciales | El refresh token rota y se persiste en cada canje; `.env` solo re-siembra cuando cambia | `RefreshTokenProvider`, `MsCredentialStore` |
| Registro y monitoreo | Tabla `audit_log` con actor, IP, acción, resultado e ID de petición | `AuditService`, `RequestTraceFilter` |

---

## Puesta en marcha

### Requisitos
- JDK 21 o superior (probado con Temurin 25)
- Docker (para PostgreSQL) o un Postgres 15+ propio
- Node 20+ (frontend)

### 1. Configuración

```bash
cp .env.example .env
```

Rellena como mínimo `DB_PASSWORD` y las variables de Firebase
(ver **[docs/firebase-setup.md](docs/firebase-setup.md)**).

Otras variables que conviene conocer: `APP_URL` (enlace de los botones de los correos),
`FECHA_CORTE_RENDICION` (amnistía), `GEMINI_API_KEY` y `GEMINI_MODEL` (lectura de facturas) y
`FFWD_CORREO_PRUEBA` (con valor, el correo de rendición de FFWD va solo a ese buzón).

Para probar sin credenciales de Microsoft, desactiva las integraciones externas:
```
MAIL_ENABLED=false
INTEGRAL_ENABLED=false
GEMINI_ENABLED=false
TURNSTILE_ENABLED=false
```

### 2. Base de datos

```bash
docker compose up -d db
```

Flyway aplica las migraciones al arrancar el backend.

### 3. Carga inicial de datos

Dos vías. **Los CSV sirven para arrancar en frío**, sin credenciales de Microsoft; **Graph
es la fuente fiel** y la que debe usarse en cuanto haya credenciales.

#### 3a. Desde CSV (sin credenciales)

```bash
cd backend
./mvnw spring-boot:run -Dspring-boot.run.arguments="\
  --paycontrol.import.enabled=true \
  --paycontrol.import.directorio=C:/Apps/Paycontrol"
```

Importa:
- `LISTA DE CUENTAS BANCARIAS.csv` → beneficiarios, ejecutivos, clientes, líneas de budget
  y el correlativo FFWW
- `ANTICIPOS_Pruebas power apps.csv` → los ~3 767 anticipos históricos

> Los ejecutivos quedan **sin correo**: el CSV exporta `Aprobador_claims` como nombre para
> mostrar, no como dirección. Se completan en el paso 3b.

#### 3b. Desde Graph (fuente autorizada)

Con `MS_*_REFRESH_TOKEN` configurados, y autenticado como administrador:

```bash
curl -X POST http://localhost:8080/api/v1/admin/sincronizacion/usuarios    -H "Authorization: Bearer <token>"
curl -X POST http://localhost:8080/api/v1/admin/sincronizacion/ejecutivos  -H "Authorization: Bearer <token>"
curl -X POST http://localhost:8080/api/v1/admin/sincronizacion/backfill    -H "Authorization: Bearer <token>"
```

Qué aporta Graph que el CSV no puede:

| | CSV | Graph |
|---|---|---|
| Nombres de columna | etiquetas traducidas | nombres internos reales |
| Fechas | texto local, zona implícita | ISO 8601 con zona |
| Campos de persona | nombre para mostrar | `LookupId` → **correo real** |
| Cambios posteriores | reexportar a mano | consulta incremental (`delta`) |

`usuarios` cachea la correspondencia identificador ↔ correo de ambos sitios; `ejecutivos`
la usa para rellenar `ejecutivo.email` desde la columna de persona `Aprobador_claims`;
`backfill` reemplaza el histórico con los datos fieles.

Después, con `SYNC_ENABLED=true`, una tarea programada trae cada 5 minutos los cambios que
hace la Power App de aprobación mediante consulta incremental, sin releer los 3 767
elementos en cada pasada.

> **Sobre escribir en los dos sistemas a la vez.** No se hace, y es deliberado: si una de
> las dos escrituras falla, ambos sistemas quedan discrepando sin que nadie se entere. El
> orden es siempre SharePoint primero (fuente de verdad) y después el espejo; el sentido
> contrario lo cubre la sincronización incremental.

**Bajas.** `backfill` y `ejecutivos` reconcilian, no solo agregan: el primero retira del
espejo los anticipos que ya no existen en SharePoint, y el segundo desactiva a los
ejecutivos que desaparecieron de la lista de cuentas. Hace falta porque la consulta
incremental solo informa de una baja si ya existía un punto de partida: lo borrado antes de
la primera pasada no se anuncia nunca. Un anticipo fantasma no es inocuo — la regla de
rendición lo cuenta como pendiente y bloquea a su titular por una deuda que ya no existe.
Ninguna de las dos operaciones toca nada si la pasada no devolvió ningún elemento, porque
eso es indistinguible de un fallo de lectura.

### 4. Backend

```powershell
.\scripts\backend.ps1
```

Disponible en `http://localhost:8080`.

> **No lo arranque con `mvnw spring-boot:run` a secas.** Ni Maven ni PowerShell leen el
> `.env` — eso solo lo hace Docker Compose. Sin esas variables la contraseña de base de
> datos cae al valor por defecto y Flyway responde `password authentication failed`, que
> parece un problema de Postgres y no lo es; además Firebase arranca en modo degradado y
> rechaza toda autenticación. El script carga el `.env` y comprueba lo imprescindible
> antes de invocar a Maven.

---

## API

| Método | Ruta | Descripción |
|---|---|---|
| `GET` | `/api/v1/catalogos/areas` | Áreas generales |
| `GET` | `/api/v1/catalogos/areas/{clave}/subareas` | Subáreas |
| `GET` | `/api/v1/catalogos/areas/{clave}/conceptos` | Conceptos del área |
| `GET` | `/api/v1/catalogos/beneficiarios?q=` | Beneficiarios con RUC y cuenta |
| `GET` | `/api/v1/catalogos/clientes?q=` | Catálogo de clientes |
| `POST` | `/api/v1/solicitudes` | Registra la solicitud |
| `GET` | `/api/v1/solicitudes/elegibilidad` | Estado de rendición del usuario |
| `GET` | `/api/v1/historial` | Historial con filtros (`global=true` si es admin) |
| `GET` | `/api/v1/historial/perfil` | Identidad y roles del usuario |
| `POST` | `/api/v1/anticipos/{id}/facturas` | Sube y analiza facturas |
| `POST` | `/api/v1/anticipos/{id}/facturas/{envioId}/confirmar` | Confirma pese a diferencias |
| `POST` | `/api/v1/anticipos/{id}/justificacion` | Justifica un anticipo sin factura |
| `POST` | `/api/v1/apelaciones` | Apela un bloqueo |
| `GET` | `/api/v1/admin/apelaciones` | Bandeja de apelaciones (ADMIN) |
| `GET` | `/api/v1/admin/aprobadores` | Reglas de aprobación por área (ADMIN) |
| `POST` | `/api/v1/admin/aprobadores` | Agrega un aprobador (ADMIN) |
| `POST` | `/api/v1/admin/aprobadores/{id}` | Modifica o activa/desactiva (ADMIN) |
| `DELETE` | `/api/v1/admin/aprobadores/{id}` | Quita la regla (ADMIN) |
| `POST` | `/api/v1/admin/aprobadores/verificar` | Resuelve en SharePoint y avisa de los que no llegarían (ADMIN) |
| `GET` | `/api/v1/admin/sincronizacion/estado` | Última ejecución y errores por origen (ADMIN) |
| `GET` | `/api/v1/admin/usuarios/buscar?nombre=` | Busca personas en Entra ID, acotado a la empresa (ADMIN) |
| `GET` | `/api/v1/admin/usuarios/lookup?correo=` | LookupId de esa persona en el sitio de anticipos (ADMIN) |
| `GET` | `/api/v1/admin/identidad/alias` | Alias correo de login ↔ correo de SharePoint (ADMIN) |
| `POST` | `/api/v1/admin/identidad/alias` | Fija un alias a mano y lo marca verificado (ADMIN) |
| `POST` | `/api/v1/admin/identidad/resolver` | Recalcula los alias contra Entra ID (ADMIN) |
| `GET` | `/api/v1/admin/identidad/admins-area` | Administradores por área (ADMIN) |
| `POST` | `/api/v1/admin/identidad/admins-area` | Delega un área a un usuario (ADMIN) |
| `GET` | `/api/v1/admin/identidad/admins-generales` | Administradores generales (ADMIN) |
| `POST` | `/api/v1/admin/identidad/admins-generales` | Otorga el rol; solo otro administrador general (ADMIN) |
| `DELETE` | `/api/v1/admin/identidad/admins-generales` | Revoca el rol; nunca a sí mismo ni a los de `ADMIN_EMAILS` (ADMIN) |
| `POST` | `/api/v1/admin/sincronizacion/{operacion}` | `usuarios` \| `ejecutivos` \| `backfill` \| `incremental` (ADMIN) |
| `GET` | `/api/v1/admin/auditoria` | Registro de actividad (ADMIN) |
| `GET` | `/api/v1/admin/credenciales` | Salud de las credenciales de Microsoft, sin exponer secretos (ADMIN) |
| `POST` | `/api/v1/solicitudes/directo` | Anticipo directo: formulario y facturas; devuelve las diferencias si hay que confirmar |
| `POST` | `/api/v1/anticipos/{id}/enviar-costos` | Envía a Costos, a mano, un directo con PDF |
| `POST` | `/api/v1/anticipos/{id}/facturas/{envioId}/confirmar-parcial` | Rinde en parte y crea el saldo |
| `POST` | `/api/v1/anticipos/{id}/cerrar-saldo` | Cierra un saldo sin factura («Aplicado») |
| `POST` | `/api/v1/anticipos/{id}/confirmar-pago` | Confirma que un anticipo se pagó |
| `GET` | `/api/v1/anticipos/{id}/gestion` | Opciones de anular y reasignar (administradores) |
| `POST` | `/api/v1/anticipos/{id}/anular` · `/anular/deshacer` · `/reasignar` | Anular (5 min para deshacer) y reasignar el ejecutivo |
| `GET` | `/api/v1/anticipos/{id}/edicion` · `POST` ídem | Corregir un anticipo devuelto por Costos |
| `GET` | `/api/v1/expedientes/bandeja/{rol}` y acciones | Bandejas de Costos, Mesa de Partes y Contabilidad |
| `GET` | `/api/v1/tablero/pendientes` | Pendientes por rendir (TABLERO, administradores) |
| `GET` | `/api/v1/avisos/mios` | Lo pendiente del usuario, para el aviso al entrar |
| `GET` | `/api/v1/saldos-abiertos` | Saldos de partición abiertos (Costos, administradores) |
| `GET`/`POST` | `/api/v1/admin/avisos` · `/prueba` · `/modo` | Avisos: estado, prueba y modo (ADMIN) |
| `GET`/`POST` | `/api/v1/destinatarios` · `/directorio` · `/{id}/quitar` · `/modo` · `/comprobar` · `/ejemplo` | Destinatarios del correo de registro (administradores generales y de área) |
| `GET`/`POST` | `/api/v1/admin/historico` · `/simular` · `/migrar` · `/retiro` · `/retirar` | Migración al histórico y retiro del origen (ADMIN) |
| `GET`/`POST` | `/api/v1/admin/particiones` · `/{id}/reintentar` | Trazabilidad del rendido parcial (ADMIN) |
| `POST` | `/api/v1/publico/acceso/enlace` | Pide el enlace «cree o cambie su contraseña»; responde siempre lo mismo (sin sesión) |
| `GET`/`POST` | `/api/v1/admin/accesos` · `/desactivar` · `/reactivar` · `/enlace` · `/segundo-factor` | Lista de acceso (ADMIN) |

### Credenciales de Microsoft

Los refresh tokens **rotan**: cada renovación devuelve uno nuevo e invalida el anterior, así que
el valor válido vive en `ms_credential`, no en `.env`. Pero cuando uno caduca —o Entra ID revoca
la familia entera, lo que ocurre si dos procesos reutilizan el mismo— hay que inyectar uno desde
fuera. Esa es la única función de estas tres variables:

| Variable | Audiencia |
|---|---|
| `MS_GRAPH_REFRESH_TOKEN` | Graph: listas, Excel, directorio de personas |
| `MS_SP_REFRESH_TOKEN` | REST clásica de SharePoint: adjuntos y `ensureuser` |
| `MS_MAIL_REFRESH_TOKEN` | Envío de correo |

**La regla**: se adopta el valor del archivo cuando su huella (`semilla_hash`) no coincide con la
del último adoptado, es decir, cuando alguien lo ha cambiado a propósito. Mientras no cambie,
manda la base de datos y la rotación sigue su curso. Las dos reglas ingenuas fallan: sembrar solo
si la fila no existe hace que editar `.env` no sirva de nada, y adoptar siempre lo configurado
pisa el token rotado —el único válido— con el caducado del archivo.

Un valor que empieza por `PEGUE_AQUI` se descarta, para que copiar `.env.example` no sobrescriba
una credencial que funciona. El estado de las tres se ve en **Administración → Sincronización →
Credenciales**; una revocada no rompe la aplicación entera, solo lo que depende de esa audiencia,
y sin esa tabla el fallo pasa desapercibido durante días.

---

## Reglas de negocio portadas

**Código de anticipo**
```
FFWW  →  FFWD-PC + correlativo global de 4 dígitos
resto →  INICIALES + ID de SharePoint (4 dígitos) + -MM-yy
```
Iniciales por concepto en la tabla `concepto_inicial`; si no figura, las dos primeras
letras. El correlativo FFWW se serializa con un *advisory lock* de Postgres: en la versión
Power Automate dos solicitudes simultáneas podían leer el mismo valor y generar códigos
duplicados.

**Integral**: exportación busca por BK, el resto por BL. Si el primer libro no encuentra
la referencia, se consulta el alternativo.

**Aprobadores**: ejecutivo del solicitante (que queda en `Asignado_a`) más los aprobadores
fijos del área, ahora en la tabla `aprobador_regla` con tramos por importe en lugar de
escritos dentro de cada acción del flujo.

El ejecutivo se busca igual que en el flujo original: la fila de *LISTA DE CUENTAS
BANCARIAS* cuyo `Ejecutivos` coincide con el `Solicitante` del anticipo **y** cuyo
`dry-reefer`, en mayúsculas, coincide con el área elegida. De ahí sale `Aprobador_claims`.

> **El LookupId de una persona pertenece a un sitio, no a la persona.** La misma persona
> puede ser la 473 en el sitio de anticipos y la 38 en el de cuentas bancarias. `sp_user`
> lleva el sitio en la clave primaria por eso: mientras la clave fue solo el correo, la
> sincronización del segundo sitio pisaba al primero y `Asignado_a` recibía un id válido que
> designaba a **otra persona**. No daba error, daba un dato equivocado.

**Rendición** *(nuevo, no existía en la Power App)*: un anticipo **pendiente de factura** (ver
«Situación de un anticipo», más abajo), pasado el periodo de gracia, sin justificación aceptada y
posterior a la fecha de corte cuenta como pendiente. Al alcanzar el umbral no se pueden registrar más solicitudes. Se desbloquea
subiendo la factura, con una justificación aceptada o con una apelación aprobada.

La deuda se atribuye **a la vez** a quien registra (`Email_usuario`) y al ejecutivo a cuyo
nombre se registra (`Solicitante`), y **solo a esos dos**. No es un detalle menor: en el
histórico, un solo operador registró 1 668 anticipos (44% del total) a nombre de 13
ejecutivos distintos, así que mirar solo uno de los dos campos atribuye mal la deuda.

Ambos quedan bloqueados y ambos pueden rendir. Un tercero **no**: que un ejecutivo tenga
pendientes no impide que otra persona le tramite un anticipo nuevo. La versión anterior sí
lo impedía, y el resultado era absurdo — bloqueaba a quien no podía rendir, porque rendir
exige ser el titular.

> **Una persona, dos direcciones.** El correo con el que se inicia sesión y el que SharePoint
> guarda en sus columnas de persona son distintos:
>
> | | |
> |---|---|
> | Login (`Email_usuario`) | `eramirezq@pe.dpworld.com` |
> | Claims (`Aprobador_claims`) | `eduardo.ramirezq@dpworld.com` |
>
> Ninguna comparación directa de correos funciona, y sin relacionarlos un ejecutivo no puede
> rendir lo que se pide a su nombre. `persona_alias` guarda el cruce, resuelto contra Entra ID
> (`GRAPH`), confirmado por el histórico (`HISTORICO`) o deducido del patrón (`DERIVADO`).
>
> **Solo un alias verificado concede permisos.** El patrón acierta casi siempre, y "casi" no
> basta: al resolver los 42 ejecutivos, el directorio corrigió cuatro casos donde la deducción
> daba una dirección equivocada (`mloza` → `mlozaa`, `avasquez` → `avasquezc`, `ltorres` →
> `ltorresd`, `mcruz` → `mcruzf`). Darlos por buenos habría dado a esas personas acceso a
> anticipos ajenos, o dejado sin bloquear a quien acumula 60 pendientes.

**Quién puede rendir o justificar**: quien registró el anticipo, el ejecutivo a cuyo nombre se
pidió, los administradores generales y los administradores del área del anticipo (`admin_area`).

**El rol de administrador general** se otorga desde el panel (`admin_general`), pero con un
punto de anclaje que la aplicación no puede tocar: los correos de `ADMIN_EMAILS` mandan
igualmente y **no se pueden revocar desde la interfaz**. Es la vía de recuperación si alguien
vacía la lista por error, y el límite al daño si alguien lograse escribir en esa tabla. Las
otras dos salvaguardas: solo un administrador general puede otorgar el rol, y nadie puede
revocárselo a sí mismo.

`FECHA_CORTE_RENDICION` implementa la **amnistía**: los anticipos anteriores no cuentan.
Sin ella, activar la regla sobre el histórico bloquearía a 38 de los 44 usuarios el primer
día. Con corte en `2026-07-27`, bloqueados: 0. El 23/09/2026 el corte se movió a esa fecha, al
cambiar la regla de qué es deuda.

**Conciliación de facturas** *(nuevo)*: se suman los totales leídos y se comparan con el
importe del anticipo, y las referencias de embarque con el BL/BK. Ante una discrepancia el
envío se detiene y pide confirmación explícita. El flujo original recibía el importe y el
BL como parámetros pero **no los usaba en ninguna acción**: solo escribía el total en
Observaciones sin comparar nada. Se leen PDF, PDF con varias facturas y ZIP; lo ya leído se
recuerda por su huella para no gastar cuota de Gemini dos veces.

**Situación de un anticipo** — una sola regla, en la vista `v_situacion_anticipo`, que leen el
bloqueo, el tablero, los avisos y el historial. Antes cada uno contaba a su manera, y el tablero
llegó a mostrar como deuda 152 anticipos ya rendidos (V19–V27):

| Situación | Cuándo | ¿Es deuda? |
|---|---|---|
| En aprobación | `Status_aprob` pendiente | no |
| Listo para contabilidad | aprobado, sin `pdf_generado` (falta que un administrador genere el PDF) | no |
| Rechazado | `Status_aprob = Rejected` | no |
| Pago por confirmar | aprobado y con PDF, sin prueba de pago | no |
| **Pendiente de factura** | aprobado, con PDF y con prueba de pago; o «En revisión» (devuelto), siempre | **sí** |
| Enviado a costos | ya rindió, falta que se cierre | no |
| Cerrado / Anulado | «Rendido a contabilidad», «Aplicado» / «Anulado» | no |

El pago **solo se da por hecho con una prueba**: `constancia_enviada`, una constancia adjunta o que
lo confirme una persona. Ni el silencio ni haber rendido lo prueban, porque hay anticipos que se
pagan después de enviar la factura. Solo lo pendiente de factura bloquea, pasados los días de
gracia desde el registro (o desde la partición, en un saldo).

**Recorrido del expediente** — al rendir, el anticipo entra en la bandeja de **Costos**, pasa a
**Mesa de Partes** y termina en **Contabilidad**, que lo cierra. Cada área puede observar o devolver
con un comentario, y quien actuó puede **deshacer durante 5 minutos**. Nada se borra del
historial del expediente: una observación sigue visible después de subsanarla. SharePoint solo
distingue tres estados («Enviado a costos», «En revisión», «Rendido a contabilidad»); los
intermedios viven aquí, y el expediente sigue a SharePoint cuando alguien cambia el Estado desde la
Power App.

**Correo de registro** — al registrar un anticipo se avisa a quien lo registró, al ejecutivo y a la
agencia, y además a los destinatarios configurados en **Sistema → Correos de registro**: por área
general (el administrador general) y por área específica (también su administrador), en Para o CC y,
si hace falta, solo para una sede (así va la copia a Costos de Paita). Se eligen del directorio de
Microsoft, personas de cualquier empresa y listas de distribución. En modo PRUEBA el aviso va solo
al buzón que envía, con una franja que dice a quién le habría llegado.

**Avisos** — resumen semanal los lunes con lo pendiente de cada persona (y la pregunta de pago),
recordatorio a 3 días del fin de la gracia y el día que vence, y un resumen para los
administradores. Las dos direcciones de Microsoft de cada persona cuentan como una. Modo PRUEBA,
ACTIVO o APAGADO en **Administración → Avisos**.

**FFWD** rinde y cierra: queda «Rendido a contabilidad», el expediente nace cerrado y Contabilidad
recibe por correo las facturas adjuntas (hasta 2,8 MB, lo que no cabe se nombra en el correo).
`FFWD_CORREO_PRUEBA` redirige ese correo a un buzón para probar.

**Anticipo directo** — la factura se adjunta al pedirlo (`Tipo_anticipo`). En SharePoint se
escribe en este orden: campos → adjuntos → código y aprobadores, para que el flujo de aprobación
«cuando se modifica un elemento» dispare una sola aprobación. Queda «Pendiente» y pasa a Costos solo
cuando llega `pdf_generado` (en la sincronización, o a mano con un comentario). Costos puede
adjuntar o corregir su factura desde su bandeja. FFWD no tiene esta opción.

**Rendido parcial** — si se rinde por menos del importe, el anticipo se parte: el original queda
con lo facturado (código `-1`) y el saldo pasa a un elemento nuevo (`-2`, `-3`…), copia del original
creada ya «Approved» y con los aprobadores después, para no disparar otra aprobación. El saldo
hereda el pago y las constancias, tiene plazo propio y se puede cerrar sin factura («Aplicado»)
por devolución, por un administrador o por quien rinde o Costos con un comentario.
**Administración → Particiones** guarda la trazabilidad.

**Anular y reasignar** — solo el administrador general o el del área: anular deja «Anulado» en
SharePoint y cierra el expediente, con 5 minutos para deshacer; reasignar cambia el Solicitante y,
con él, quién rinde, el bloqueo y el tablero. Ambas piden motivo.

**Acceso** — entra quien está en la **lista de acceso**, no quien tiene un dominio: las agencias de
aduana registran con correos de cualquier proveedor. El personal de DP World que ya registró
anticipos, los ejecutivos activos y quien tiene un rol se añaden solos; las agencias y el resto,
desde **Administración → Accesos**. Cada persona crea su cuenta con «¿Primera vez u olvidó su
contraseña?»: si está autorizada, recibe desde el buzón corporativo un enlace para definir la
contraseña, y después inscribe su TOTP. La pantalla responde lo mismo esté o no en la lista. Una
agencia es solo solicitante: nunca recibe roles. Se comprueba en cada petición.

**Tablero de pendientes** — cuánto y quién debe factura, por persona, con lo que ya está en Costos.
Lo ven el rol TABLERO, los administradores generales y los de área (lo suyo).

**Histórico** — lo rendido, anulado y aplicado se copia a `Historico_Anticipos` con adjuntos e
historial de versiones, y después se **retira** de la lista de trabajo a la papelera de reciclaje
(93 días), escribiendo RETIRAR. Antes de retirar cada uno se comprueba contra SharePoint que la
copia es suya, que no cambió ningún dato desde la copia y que están todos los adjuntos. En
PayControl nada desaparece: queda archivado con su expediente y sus documentos, que se leen del
histórico. El desfase se decide por contenido: un flujo diario de Power Automate crea versiones
vacías en anticipos cerrados, y esas no cuentan.

---

## Estado (28/09/2026)

En uso sobre los datos reales. Las siete fases de las observaciones del 22/09 están aprobadas; el
detalle de cada decisión está en [`docs/specs/`](docs/specs):

| Documento | Qué recoge |
|---|---|
| [observaciones-22-09.md](docs/specs/observaciones-22-09.md) | Plan en 7 fases, decisiones y criterios de aprobación |
| [anticipo-directo.md](docs/specs/anticipo-directo.md) | Tipo de anticipo y envío a Costos |
| [rendido-parcial.md](docs/specs/rendido-parcial.md) | Particiones, saldos y cierre sin factura |
| [migracion-historico.md](docs/specs/migracion-historico.md) | Copia al histórico y retiro del origen |
| [acceso-lista-blanca.md](docs/specs/acceso-lista-blanca.md) | F6: lista de acceso, agencias y autorregistro |

| Módulo | Estado |
|---|---|
| Acceso con MFA (TOTP), lista de acceso y autorregistro (F6) | desplegado, falta la prueba de aprobación |
| Solicitud (pago por anticipo y directo) con correo de registro | listo |
| Historial y rendición con lectura de facturas (Gemini) | listo |
| Bandejas de Costos, Mesa de Partes y Contabilidad | listo |
| Avisos por correo y en la aplicación | listo |
| Tablero de pendientes | listo |
| Administración: aprobadores, accesos, identidad, sincronización, histórico, avisos, particiones | listo |

**Antes de producción**:
- Reactivar Turnstile (`TURNSTILE_ENABLED=true` y `VITE_TURNSTILE_SITE_KEY`, y reconstruir).
- En Firebase, desmarcar **Enable create (sign-up)** (ver `docs/firebase-setup.md`, paso 4).
- Cuentas de prueba y matriz de roles (F7).

## Pruebas

```bash
cd backend && ./mvnw test      # 40 pruebas; necesita Docker (Postgres efímero con Testcontainers)
cd frontend && npm test        # Vitest
cd e2e && npm test             # Playwright, de extremo a extremo y de solo lectura (ver e2e/README.md)
```

La de extremo a extremo recorre el bundle de producción en un navegador y no escribe nada, así que
corre también contra producción después de cada despliegue. El despliegue está en
[`docs/despliegue.md`](docs/despliegue.md).

La prueba más importante es `SituacionAnticipoVistaTest`: aplica todas las migraciones a un Postgres
real y comprueba cada regla de la situación de un anticipo. Cada una de esas reglas se corrigió
alguna vez por un caso real mal contado. Las pruebas ya encontraron un fallo: la copia a Costos de
Paita comparaba la sede con «PAITA», pero el formulario guarda «PAI».

### Levantar el entorno

Todo en contenedores (lo habitual):

```powershell
docker compose up -d --build     # PostgreSQL, backend y frontend en http://localhost:8081
```

O en desarrollo, por separado:

```powershell
docker compose up -d db          # PostgreSQL en 127.0.0.1:5432
.\scripts\backend.ps1            # http://localhost:8080  (carga el .env)
cd frontend; npm run dev         # http://localhost:5173  (Vite lee su propio .env)
```

En desarrollo, Vite reenvía `/api` al backend, así que no hay peticiones entre orígenes
distintos y CORS no interviene.
