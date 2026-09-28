# Configuración de Firebase Authentication para PayControl

Guía completa desde cero. Al terminar tendrás login con segundo factor obligatorio,
restringido a la lista de correos autorizados, y las credenciales listas para el `.env`.

Tiempo estimado: 30–40 minutos.

---

## Qué vamos a montar

```
Navegador                    Firebase                     Backend Java
────────────                 ────────────                 ──────────────
usuario + clave    ────────▶ verifica credencial
                             pide segundo factor
código TOTP        ────────▶ valida
                   ◀──────── ID token (JWT firmado)
ID token           ─────────────────────────────────────▶ verifica firma con
  (Authorization: Bearer)                                 claves públicas de Google
                                                          comprueba lista, MFA
                                                          y correo verificado
```

Punto importante: **Firebase autentica, el backend autoriza**. Firebase confirma quién
es la persona; quién puede hacer qué lo decide el backend con
la lista de acceso (`acceso_autorizado`) y `paycontrol.rules.admin-emails`. Nunca confíes en un
claim del cliente para dar permisos.

---

## Paso 1 — Crear el proyecto

1. Entra en <https://console.firebase.google.com> con una cuenta Google.
2. **Agregar proyecto** → nombre `paycontrol-dpworld`.
3. Google Analytics: **desactívalo**. No aporta nada aquí y evita enviar telemetría de
   uso interno a un tercero.
4. Espera a que se cree y entra al proyecto.

---

## Paso 2 — Habilitar el proveedor de acceso

1. Menú lateral → **Compilación → Authentication** → **Comenzar**.
2. Pestaña **Sign-in method**.
3. Habilita **Correo electrónico/contraseña**.
   - Activa la primera opción (*Correo electrónico/contraseña*).
   - Deja desactivado *Vínculo de correo electrónico*: el login sin contraseña complica
     exigir MFA de forma coherente.

> **¿Y Google como proveedor?** Si lo habilitas, alguien con un Gmail personal podría
> autenticarse. El backend lo rechazaría por no estar en la lista, pero es ruido innecesario en los
> logs. Con correo y contraseña más MFA es suficiente y el control es más simple.

---

## Paso 3 — Activar el segundo factor (lo importante)

MFA requiere **Firebase Authentication with Identity Platform**. La actualización es
gratuita en su nivel base y cubre 50 000 usuarios activos al mes.

1. En **Authentication → Sign-in method**, baja hasta **Opciones avanzadas**.
2. Si ves *Autenticación de varios factores*, pulsa **Actualizar** para habilitar Identity
   Platform. Cuando ya está hecho, la cabecera de la página dice
   *"Authentication with Identity Platform"*.

### TOTP no aparece en la consola, y no es un error tuyo

La consola de Firebase **solo expone SMS** como segundo factor. TOTP existe y está
soportado, pero se configura únicamente por Admin SDK o por la API REST de Identity
Toolkit. Por eso en *Opciones avanzadas* solo ves «Autenticación de varios factores a
través de SMS».

Merece la pena insistir en TOTP en vez de conformarse con SMS: el SMS tiene coste por
mensaje, depende de la operadora y es vulnerable a *SIM swapping*.

**Necesitas antes la cuenta de servicio del Paso 6.** Hazlo ahora y vuelve aquí.

Con el JSON descargado:

```bash
cd tools
npm install
node habilitar-totp.mjs ../backend/secrets/firebase-service-account.json
```

El script imprime la configuración antes y después. Al terminar, TOTP queda activo aunque
la consola siga sin mostrarlo.

<details>
<summary>Alternativa sin Node: llamada REST directa</summary>

Requiere un token con scope `cloud-platform`, por ejemplo con `gcloud auth
print-access-token`:

```bash
curl -X PATCH   "https://identitytoolkit.googleapis.com/admin/v2/projects/paycontrol-dpworld/config?updateMask=mfa"   -H "Authorization: Bearer $(gcloud auth print-access-token)"   -H "Content-Type: application/json"   -d '{
    "mfa": {
      "state": "ENABLED",
      "providerConfigs": [
        { "state": "ENABLED", "totpProviderConfig": { "adjacentIntervals": 5 } }
      ]
    }
  }'
```
</details>

### Sobre `state`: ENABLED frente a MANDATORY

El script deja `ENABLED`, no `MANDATORY`, y es deliberado. Con `MANDATORY`, cualquier
usuario que todavía no haya inscrito su factor queda fuera de inmediato. La secuencia
segura es: `ENABLED` → que el equipo inscriba su TOTP → cambiar a `MANDATORY`.

Mientras tanto el backend ya rechaza a quien no tenga segundo factor, porque
`AUTH_REQUIRE_MFA=true` comprueba el claim `sign_in_second_factor` del token. Durante el
despliegue inicial conviene dejarlo en `false` y activarlo cuando todos estén inscritos.

## Paso 4 — Restringir quién entra

Desde el 28/09/2026 no se filtra por dominio sino por **lista de correos** (F6, ver
[`specs/acceso-lista-blanca.md`](specs/acceso-lista-blanca.md)): las agencias de aduana entran
con correos de cualquier proveedor. Tres capas:

**En Firebase**:
1. **Authentication → Settings → Authorized domains**: deja solo `localhost` (desarrollo) y el
   dominio donde publicarás la aplicación.
2. **Authentication → Settings → User actions**: desmarca **Enable create (sign-up)**. Las
   cuentas las crea el backend al enviar el enlace «cree su contraseña»; nadie debe poder
   crearlas desde el navegador.

**En el backend** (la que realmente manda): la tabla `acceso_autorizado`, que se gestiona en
**Administración → Accesos**. Un token de un correo que no está en la lista, o está desactivado,
se rechaza en cada petición aunque Firebase lo haya emitido. `ADMIN_EMAILS` entra siempre.

---

## Paso 5 — Registrar la aplicación web (frontend)

1. **Configuración del proyecto** (engranaje) → pestaña **General**.
2. En *Tus apps*, pulsa el icono **`</>`** (Web).
3. Alias: `paycontrol-web`. **No** marques Firebase Hosting.
4. Copia el objeto `firebaseConfig` que aparece:

```js
const firebaseConfig = {
  apiKey: "AIza...",
  authDomain: "paycontrol-dpworld.firebaseapp.com",
  projectId: "paycontrol-dpworld",
  appId: "1:123...:web:abc..."
};
```

Estos valores van al `.env` del **frontend**:

```
VITE_FIREBASE_API_KEY=AIza...
VITE_FIREBASE_AUTH_DOMAIN=paycontrol-dpworld.firebaseapp.com
VITE_FIREBASE_PROJECT_ID=paycontrol-dpworld
VITE_FIREBASE_APP_ID=1:123...:web:abc...
```

> **La `apiKey` de Firebase no es un secreto.** Va incrustada en cualquier app web de
> Firebase y es pública por diseño: solo identifica el proyecto, no autoriza nada. Quien
> la tenga no puede leer tus datos, porque cada petición al backend exige un ID token
> firmado. Es distinto de la clave de servicio del Paso 6, que sí es un secreto absoluto.

---

## Paso 6 — Crear la cuenta de servicio (backend)

> Este paso es además **prerrequisito del Paso 3**: el script que habilita TOTP
> necesita esta credencial.

1. **Configuración del proyecto** → pestaña **Cuentas de servicio**.
2. **Generar nueva clave privada** → **Generar clave**. Se descarga un JSON.
3. Guárdalo en `backend/secrets/firebase-service-account.json`.

```bash
mkdir -p backend/secrets
mv ~/Downloads/paycontrol-dpworld-firebase-adminsdk-*.json \
   backend/secrets/firebase-service-account.json
```

4. Comprueba que `.gitignore` lo excluye (ya está: `secrets/` y `*service-account*.json`).

**Este archivo sí es un secreto crítico.** Permite emitir tokens en nombre de cualquier
usuario. Si alguna vez se filtra, revócalo desde
*Google Cloud Console → IAM y administración → Cuentas de servicio → Claves*.

En el `.env` del backend:
```
FIREBASE_PROJECT_ID=paycontrol-dpworld
FIREBASE_CREDENTIALS_PATH=./secrets/firebase-service-account.json
```

---

## Paso 7 — Dar de alta a los usuarios

Como el registro público está cerrado, las cuentas se crean desde la consola:

1. **Authentication → Users → Agregar usuario**.
2. Correo corporativo (`nombre@pe.dpworld.com`) y una contraseña temporal.
3. Repite para cada solicitante.

En el primer acceso, la aplicación pedirá a cada usuario que inscriba su segundo factor
escaneando un QR con Microsoft Authenticator o Google Authenticator.

### Verificación de correo: obligatorio, y no por el motivo evidente

Firebase marca `emailVerified: false` en toda cuenta creada a mano. Eso importa por dos
razones, y la primera es la que bloquea:

1. **Firebase exige `emailVerified: true` para inscribir un segundo factor.** Sin esto,
   TOTP no se puede activar y el usuario no podrá completar el login. No es una
   comprobación del backend: es de Firebase.
2. El backend además rechaza los tokens sin verificar cuando
   `AUTH_REQUIRE_VERIFIED_EMAIL=true`.

Dos caminos: que cada usuario complete el enlace de verificación que envía la aplicación,
o marcarlas administrativamente. Para cuentas creadas por TI sobre correos corporativos
conocidos, lo segundo es defendible: el control del buzón ya está acreditado fuera de
banda. **No lo hagas** con cuentas de autoservicio ni con dominios externos, donde
`emailVerified` es justamente lo que impide registrarse con un correo ajeno.

```bash
cd tools
npm install

node usuarios.mjs listar            # estado de cada cuenta
node usuarios.mjs verificar --todos # marca las que falten
```

`listar` muestra, por cuenta, si está verificada, qué segundo factor tiene inscrito y si
está activa. Es la forma rápida de saber si ya puedes subir `AUTH_REQUIRE_MFA` a `true`.

El segundo factor **lo inscribe cada usuario** la primera vez que entra, escaneando un QR
con Microsoft Authenticator o Google Authenticator. No se puede inscribir por ellos: la
clave secreta se genera en su dispositivo.

## Paso 8 — Cloudflare Turnstile (CAPTCHA)

El informe de seguridad pide explícitamente mecanismos antifraude. Turnstile es gratuito
y no muestra puzzles al usuario.

1. Entra en <https://dash.cloudflare.com> → **Turnstile** → **Add Site**.
2. Nombre: `paycontrol`. Dominios: el tuyo y `localhost`.
3. Modo del widget: **Managed**.
4. Copia las dos claves:
   - **Site Key** (pública) → `VITE_TURNSTILE_SITE_KEY` en el frontend.
   - **Secret Key** (privada) → `TURNSTILE_SECRET_KEY` en el `.env` del backend.

El backend valida el token contra Cloudflare en cada envío de solicitud y de facturas. Si
Cloudflare no responde, **se rechaza la petición**: una caída de red no debe convertirse
en una puerta abierta.

---

## Resumen de variables

**Backend** (`.env`):
```
AUTH_PROVIDER=firebase
AUTH_REQUIRE_MFA=true
AUTH_REQUIRE_VERIFIED_EMAIL=true
FIREBASE_PROJECT_ID=paycontrol-dpworld
FIREBASE_CREDENTIALS_PATH=./secrets/firebase-service-account.json
TURNSTILE_SECRET_KEY=0x4AAA...
ADMIN_EMAILS=fpoma@pe.dpworld.com
```

**Frontend** (`frontend/.env`):
```
VITE_API_URL=http://localhost:8080
VITE_FIREBASE_API_KEY=AIza...
VITE_FIREBASE_AUTH_DOMAIN=paycontrol-dpworld.firebaseapp.com
VITE_FIREBASE_PROJECT_ID=paycontrol-dpworld
VITE_FIREBASE_APP_ID=1:123...:web:abc...
VITE_TURNSTILE_SITE_KEY=0x4AAA...
```

---

## Comprobación

Con el backend levantado:

```bash
# Sin token → 401
curl -i http://localhost:8080/api/v1/catalogos/areas

# Con un ID token obtenido desde el navegador tras iniciar sesión
curl -i http://localhost:8080/api/v1/catalogos/areas \
     -H "Authorization: Bearer <ID_TOKEN>"
```

Para obtener el token durante las pruebas, en la consola del navegador con la sesión
iniciada:
```js
await firebase.auth().currentUser.getIdToken()
```

Qué debe pasar en cada caso:

| Situación | Respuesta esperada |
|---|---|
| Sin cabecera `Authorization` | `401 no_autenticado` |
| Token caducado o manipulado | `401 no_autenticado` |
| Correo fuera de la lista de acceso | `401` + registro `no_autorizado` en `audit_log` |
| Usuario sin segundo factor inscrito | `401` + registro `mfa_requerido` |
| Usuario válido | `200` con el catálogo |

Cada rechazo queda en la tabla `audit_log` con IP y motivo, que es la base de la
detección de patrones anómalos que pide el informe.

---

## AVISO: no deje abierta la consola de Firebase mientras prueba el MFA

Con la página **Authentication → Users** de la consola de Firebase abierta, el segundo
factor recién inscrito **desaparece del servidor entre 17 y 45 segundos después**. El
usuario queda atrapado en un ciclo: inscribe el QR, entra, y al volver a acceder recibe
`auth/invalid-mfa-enrollment-id` porque el factor que el reto menciona ya no existe.

Cómo se comprobó, y qué queda descartado:

| Sospechoso | Cómo se descartó |
|---|---|
| Configuración del proyecto, reloj, códigos | `tools/probar-totp.mjs` completa el ciclo entero por REST, repetidamente |
| El backend | Llamada real con token MFA → `200` con perfil, y el factor vivo 60 s después |
| Tareas programadas y `catch` de compensación | Las 3 `@Scheduled` no tocan Firebase; `revokeSessions` y `setRoles` no los invoca nadie |
| El frontend | Cero llamadas a `unenroll`; en la captura de red completa no hay `withdraw` ni `accounts:update` |
| Extensiones del navegador | El fallo desaparece al cerrar la consola, con las extensiones activas |

**El mecanismo exacto no está probado**: es una correlación reproducida cuatro veces, no
una causa demostrada. Para nombrarlo haría falta conceder `roles/logging.viewer` a la
cuenta de servicio y activar los registros de **acceso a datos** de Identity Toolkit API
(vienen apagados de fábrica), y luego consultar `tools/auditoria.mjs`.

Regla práctica: **cierre esa pestaña antes de inscribir o probar el segundo factor.**

### Herramientas de diagnóstico

Todas viven en `tools/` y se ejecutan con `node <script>`:

| Script | Para qué |
|---|---|
| `mfa.mjs estado [correo]` | Factores inscritos, fecha de inscripción y marca de revocación |
| `mfa.mjs limpiar <correo>` | Borra los factores de una cuenta: devuelve una inscripción rota al punto de partida |
| `mfa-vigilar.mjs <correo>` | Vigila la cuenta y avisa **cuando** cambian sus factores. Fue lo que situó el borrado en el tiempo |
| `mfa-crudo.mjs <correo>` | `mfaInfo` tal cual lo devuelve el servidor, sin el mapeo del Admin SDK |
| `probar-totp.mjs <API_KEY> [dominio]` | Ciclo TOTP completo con una cuenta desechable que se autoelimina. Comprueba si el proyecto está sano |
| `auditoria.mjs [minutos]` | Registros de auditoría de Google: quién modificó la cuenta |

---

## Migrar a Entra ID más adelante

Si TI aprueba el SSO corporativo, el cambio es de configuración, no de código:

```
AUTH_PROVIDER=entra
ENTRA_ISSUER_URI=https://login.microsoftonline.com/<tenant-id>/v2.0
ENTRA_AUDIENCE=<application-id>
```

`FirebaseTokenVerifier` y `EntraTokenVerifier` implementan la misma interfaz
`TokenVerifier`, y el resto del backend no distingue cuál está activa. Con Entra, además,
el MFA lo impone la política corporativa y el `Email_usuario` que se graba en SharePoint
pasa a ser la misma identidad dueña del dato.
