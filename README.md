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
   ├── verifica identidad, dominio y MFA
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
| 2. Sin autenticación al enviar | ID token verificado criptográficamente + dominio + MFA + correo verificado | `AuthTokenFilter`, `FirebaseTokenVerifier` |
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

**Rendición** *(nuevo, no existía en la Power App)*: un anticipo sin factura, pasado el
periodo de gracia, sin justificación aceptada y posterior a la fecha de corte cuenta como
pendiente. Al alcanzar el umbral no se pueden registrar más solicitudes. Se desbloquea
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
día. Con corte en `2026-07-27`, bloqueados: 0.

**Conciliación de facturas** *(nuevo)*: se suman los totales leídos y se comparan con el
importe del anticipo, y las referencias de embarque con el BL/BK. Ante una discrepancia el
envío se detiene y pide confirmación explícita. El flujo original recibía el importe y el
BL como parámetros pero **no los usaba en ninguna acción**: solo escribía el total en
Observaciones sin comparar nada.

---

## Estado

**Backend** — verificado contra producción: migraciones, importación de 3 767 anticipos,
credenciales de Microsoft (las tres audiencias), resolución de sitios, esquema real de
ambas listas, sincronización de catálogos y backfill desde Graph.

**Frontend** — en construcción.

| Pieza | Estado |
|---|---|
| Acceso con correo y contraseña | listo |
| Reto de segundo factor (TOTP) | listo |
| Inscripción del segundo factor con QR | listo |
| Selección de área + aviso de bloqueo | listo |
| Formulario de solicitud | listo |
| Historial con filtros | listo |
| Carga de facturas con conciliación | listo |
| Panel de administración (aprobadores + identidad + sincronización) | listo |

Pendiente además: sincronización incremental en marcha (`SYNC_ENABLED=true`) y batería de
pruebas automatizadas.

### Levantar el entorno

```powershell
docker compose up -d db          # PostgreSQL en 127.0.0.1:5432
.\scripts\backend.ps1            # http://localhost:8080  (carga el .env)
cd frontend; npm run dev         # http://localhost:5173  (Vite lee su propio .env)
```

En desarrollo, Vite reenvía `/api` al backend, así que no hay peticiones entre orígenes
distintos y CORS no interviene.
