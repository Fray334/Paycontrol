# Captcha (Cloudflare Turnstile): reactivarlo y proteger la entrada

Pedido el 30/09/2026, antes del despliegue en Azure. Retoma la fase F9 del plan.

## Qué hay hoy

- Turnstile está **programado pero apagado** (`TURNSTILE_ENABLED=false`, sin site key en el bundle).
  Cuando se enciende, el backend lo exige en: registrar un anticipo (normal y directo), subir y
  confirmar facturas, cerrar un saldo, enviar un directo a Costos y pedir el enlace de contraseña.
- El widget ya existe en Cloudflare (site key `0x4AAAAAAD_Xf…`) y la secret key está en el `.env`.
- El **inicio de sesión no tiene captcha**.

## Recomendación: automático, no casilla

| | Casilla siempre visible | **Automático (modo «Managed», invisible)** |
|---|---|---|
| Qué ve una persona normal | Una casilla que marcar en cada acceso | Nada |
| Qué ve un tráfico sospechoso | La casilla | La casilla o un reto |
| Seguridad | La misma: Cloudflare decide por las señales del navegador, no por el clic | La misma |
| Encaja con lo que ya hay | No: hoy el widget es invisible | Sí: es como funciona en los formularios |

Marcar la casilla no añade seguridad: Cloudflare decide igual, analizando el navegador; el clic
solo añade fricción. Por eso, **automático**: invisible para las personas, y con casilla solo
cuando Cloudflare sospecha.

## El problema de fondo del acceso

El acceso no pasa por nuestro servidor: el navegador envía correo y contraseña **directamente a
Firebase** (Google), y el segundo factor también. Un captcha que solo se muestre en la pantalla no
protege nada: un bot puede saltarse la pantalla y llamar a Firebase directamente.

Lo que ya protege hoy la entrada:
- Firebase limita los intentos fallidos por cuenta y por IP («Demasiados intentos»).
- El segundo factor TOTP: con una contraseña adivinada no basta para entrar.
- La lista de acceso: una cuenta que no está en la lista no obtiene datos.

## Diseño: «sesión verificada»

Nuestro servidor no puede frenar el intento de contraseña, pero sí puede negarse a servir datos a
una sesión que no pasó el captcha. Así, entrar por fuera de la pantalla no sirve de nada.

1. Al pulsar **Ingresar**, antes de enviar la contraseña, se ejecuta Turnstile (invisible salvo
   sospecha). Sin token no se envía nada a Firebase.
2. Tras la contraseña y el código TOTP, la aplicación envía ese token a
   `POST /api/v1/sesion/verificar`. El backend lo valida con Cloudflare y anota la sesión como
   verificada: usuario + instante del inicio de sesión (`auth_time` del token de Firebase).
3. **Cada petición** comprueba que su sesión esté verificada. Si no, responde 401 con el motivo
   `humano_no_verificado`, y la aplicación hace una verificación invisible y reintenta. Si
   Cloudflare sospecha, aparece la casilla.
4. La verificación dura lo que dura la sesión: el `auth_time` no cambia al renovar el token cada
   hora. Cerrar sesión y volver a entrar crea una sesión nueva, que se verifica de nuevo.
5. Las sesiones abiertas antes del cambio no se cierran: en la primera petición pasan la
   verificación invisible.
6. Se mantiene el captcha de las operaciones que ya lo tenían (registrar, facturas…).

Un bot que obtenga una contraseña y el TOTP (algo improbable) y entre por fuera de la pantalla
consigue un token de Firebase, pero la API no le entrega nada.

## Prueba de extremo a extremo con el captcha encendido

Un navegador automatizado es exactamente lo que Turnstile debe frenar, así que la suite no puede
pasar el captcha real. Tampoco se abre ninguna excepción (sería un agujero):

- **En local**: la suite se ejecuta contra un frontend construido con las **claves de prueba**
  públicas de Cloudflare (`1x00000000000000000000AA` / `1x0000000000000000000000000000000AA`), que
  siempre pasan. Así se prueba todo el recorrido, captcha incluido.
- **Contra producción**: modo **asistido**. Chrome se abre en pantalla y, si Cloudflare muestra la
  casilla, la marca la persona que ejecuta la prueba; la suite espera y sigue.

## Lo que necesito de ti (en el panel de Cloudflare)

1. Entra a <https://dash.cloudflare.com> con la cuenta donde está el widget → menú **Turnstile**.
2. Abre el widget cuya site key empieza por `0x4AAAAAAD_Xf` → **Settings**:
   - **Widget Mode**: **Managed**. Si está en «Non-interactive» o «Invisible», cámbialo y pulsa
     Save.
   - **Hostname Management**: debe estar `localhost`, para probar en local. Añade además el nombre
     del servidor de Azure cuando lo tengamos (ver más abajo).
3. **Secret key**: si no sabes con certeza que la del `.env` es la de este widget, pulsa
   **Rotate secret key**, cópiala y pégala tú en el `.env` de la raíz, en `TURNSTILE_SECRET_KEY=`.
   No me la pases por el chat.
4. Dime qué había en *Widget Mode* y en *Hostnames*.

El resto (activar `TURNSTILE_ENABLED`, poner la site key en el bundle y reconstruir) lo hago yo:
la site key es pública.

## Aprobación

1. Entras normalmente y **no ves nada** del captcha. En el panel de Turnstile, el intento aparece
   como resuelto.
2. Registrar un anticipo y subir una factura funcionan igual que antes, sin casilla.
3. «¿Primera vez u olvidó su contraseña?» funciona y llega el enlace.
4. La prueba directa (la hago yo delante de ti): un token de Firebase obtenido fuera de la pantalla
   recibe 401 `humano_no_verificado` de la API.
5. La suite de extremo a extremo pasa las 14 en local con las claves de prueba.
6. En Chrome, con **Herramientas de desarrollo → Network conditions → User agent** puesto como
   un bot, o desde una VPN, puede aparecer la casilla. Al marcarla, entras.
