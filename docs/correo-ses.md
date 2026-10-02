# Correo desde `notificaciones@paycontrol.pro` con Amazon SES

Decidido el 03/10/2026; guía rehecha el mismo día sobre la consola en español, región Ohio. PayControl deja de enviar con el token de Microsoft de una persona (la
cuenta se deshabilitó el 01/10 y se cortaron los avisos) y pasa a enviar desde un buzón propio del
dominio `paycontrol.pro`, a través de Amazon SES.

## Por qué Amazon SES y no un plan gratuito

Medido el 03/10 sobre los últimos 60 días: unos **15 anticipos al día** (pico de **86** en un día),
cada aviso a ~6 personas, más los resúmenes de los lunes (~50). En total, ~700–900 correos al mes y
hasta ~500 destinatarios en un día fuerte.

| Servicio | Gratis | Tope | Con este volumen |
|---|---|---|---|
| Brevo | 300 al día | diario | el día de 86 anticipos se queda corto |
| Resend | 3 000 al mes | 100 al día | se queda corto los días fuertes |
| **Amazon SES** | 3 000 al mes el primer año | sin tope práctico (tras salir del *sandbox*) | ~0,40 USD/mes después del primer año |

## Cómo queda

```
PayControl ──SMTP (TLS)──▶ Amazon SES (Ohio) ──▶ buzones de DP World, agencias…
                remitente: PayControl <notificaciones@paycontrol.pro>
                firmado con DKIM de paycontrol.pro (registros en Cloudflare)
```

`notificaciones@paycontrol.pro` **solo envía**: SES no tiene buzón de entrada. Los correos ya
dicen «no responda». (Opcional, al final: reenviar lo que llegue a esa dirección a tu Gmail.)

## Antes de empezar

- **El DNS de `paycontrol.pro` debe estar en Cloudflare** (paso 2 de `docs/despliegue.md`): ahí se
  ponen los registros que pide SES. Si todavía está en Hostinger, haz ese paso primero.
- Una **tarjeta** con compras internacionales habilitadas (AWS cobra 1 USD de verificación que
  devuelve).
- Un **teléfono** para el SMS de verificación de AWS.

---

## Paso 1 — Crear la cuenta de AWS (15 min)

1. Entra a <https://aws.amazon.com> → **Create an AWS Account** (arriba a la derecha).
2. **Root user email**: un correo tuyo que vayas a conservar (por ejemplo `fraypomarx@gmail.com`).
   **AWS account name**: `PayControl`. Pulsa **Verify email address**, copia el código que llega y
   pulsa **Verify**.
3. Elige una **contraseña** larga y guárdala en tu gestor de contraseñas.
4. **Contact information**: *How do you plan to use AWS?* → **Personal**. Nombre, teléfono
   (`+51 9XXXXXXXX`), país **Peru** y dirección reales. Acepta el contrato.
5. **Billing information**: los datos de la tarjeta. Se hace un cargo temporal de ~1 USD.
6. **Confirm your identity**: SMS al teléfono, escribe el código.
7. **Support plan**: **Basic support - Free**. → **Complete sign up**.
8. Entra a la consola: <https://console.aws.amazon.com> → **Root user** → tu correo y contraseña.

**Proteger la cuenta (imprescindible)** — quien entre en ella podría enviar correos en nombre de
PayControl:

9. Arriba a la derecha, tu nombre de cuenta → **Credenciales de seguridad** (*Security credentials*)
   → **Autenticación multifactor (MFA)** → **Asignar dispositivo MFA** → nombre `telefono`, tipo
   **Aplicación de autenticación** → escanea el QR con tu aplicación (la misma del TOTP de
   PayControl sirve) → escribe dos códigos seguidos → **Agregar MFA**.

**Que no haya sorpresas en la factura:**

10. Busca **Presupuestos** (*Budgets*) en la barra superior → **Crear un presupuesto** → **Usar una
    plantilla** → **Presupuesto de costos mensual** → importe **5 USD** → tu correo en
    *Destinatarios de correo electrónico* → **Crear presupuesto**. Te avisa
    si algún mes se acerca a 5 USD (con este volumen no debería pasar de 1).

## Paso 2 — La región: Ohio

La consola de AWS trabaja por regiones y todo lo de SES vive en una. Arriba a la derecha aparece la
región activa. La cuenta de PayControl usa **Estados Unidos (Ohio)** (`us-east-2`); no la cambies:
si después miras SES en otra región, parecerá que no hay nada.

Valores de Ohio que aparecen más abajo:

| Qué | Valor en Ohio |
|---|---|
| Servidor SMTP | `email-smtp.us-east-2.amazonaws.com`, puerto 587 |
| MX del dominio MAIL FROM | `feedback-smtp.us-east-2.amazonaws.com` |

> Si alguna vez usas otra región, cambia `us-east-2` por la suya en los dos. Copia siempre lo que
> muestre SES: manda sobre esta tabla.

## Paso 3 — Asistente «Prepárese» de SES (10 min + espera)

Busca **SES** (o «Amazon Simple Email Service») en la barra superior. La primera vez abre el
asistente **Prepárese**, con siete pasos a la izquierda.

**Paso 1 — Agregar la dirección de correo electrónico.** Escribe `fraypomarx@gmail.com`. Amazon le
manda un enlace para verificarla: ábrelo cuando llegue. Sirve para probar mientras la cuenta esté
en *sandbox* (paso 5).

**Paso 2 — Agregar un dominio de envío.**
- **Dominio de envío**: `paycontrol.pro`.
- **Dominio MAIL FROM**: `correo` (queda `correo.paycontrol.pro`). Es el subdominio técnico al que
  vuelven los rebotes; no es un buzón ni se ve en los correos. No uses `soporte`: confunde, porque
  parece una dirección de atención.
- **Comportamiento en caso de error MX**: **Utilizar el dominio MAIL FROM predeterminado**. Si
  algún día falla el registro MX, el correo sale igual.
- Si aparecen opciones de **DKIM**: **Easy DKIM**, **RSA_2048_BIT** y firmas **habilitadas**
  (vienen así por defecto).

**Paso 3** (si aparece algo sobre supervisión o conjunto de configuración): deja lo que propone y
pulsa **Siguiente**.

**Paso 4 — Mejoras en la capacidad de entrega** (*opcional*): sus tres interruptores **vienen
encendidos**; **apágalos todos** antes de pulsar **Siguiente**:
- **Administrador virtual de entrega**: de pago por correo enviado; paneles y recomendaciones para
  envíos masivos. El panel gratuito de SES basta.
- **Seguimiento de la interacción**: el más importante de apagar. Mete una imagen invisible de
  rastreo y **reescribe todos los enlaces** para que pasen por un dominio de Amazon, incluidos
  «Crear mi contraseña» e «Ir a PayControl»; los filtros corporativos desconfían de los enlaces
  redirigidos. Y rastrear quién abre un aviso de trabajo no hace falta.
- **Entrega compartida optimizada**: parte del mismo servicio de pago; no hace falta con este
  volumen. Lo que hace que el correo llegue es DKIM, SPF y DMARC (paso 4 de esta guía).

En el mismo paso, más abajo, **Configuración de validación automática**: **desmarca «Activado»**.
Se cobra por dirección validada y, si SES cree que una dirección no es válida, cancela el envío sin
avisar: un aviso a una agencia con un correo poco común podría no salir nunca. Los destinatarios de
PayControl salen del directorio, de la lista de acceso o del anticipo; la protección que sí importa
es la **supresión a nivel de cuenta** (no reintentar lo que ya rebotó), que viene activada, es
gratis y se deja así.

En el paso 7 (Revisar), la capacidad de entrega y la validación deben salir **desactivadas**.

**Paso 5 — Cree su grupo de IP dedicadas** (*opcional*): **no**. Una IP dedicada cuesta unos 25 USD
al mes y solo tiene sentido con cientos de miles de correos. Siguiente / Omitir.

**Paso 6 — Agregar administración de inquilinos** (*opcional*): **no**. Es para empresas que envían
en nombre de muchos clientes. Siguiente / Omitir.

**Paso 7 — Revisar y comenzar a usar SES**: comprueba que diga `paycontrol.pro` y `correo.paycontrol.pro`
y pulsa **Comenzar a usar SES** (o el botón final que aparezca).

Al terminar, SES te lleva a una página con tareas pendientes, entre ellas **Verificar el dominio de
envío**. Ábrela, o ve a menú izquierdo **Configuración → Identidades → paycontrol.pro**. En la
pestaña **Autenticación** (o en **Publicar registros DNS**) están los registros que hay que poner:

- **3 registros CNAME** (DKIM): nombre del tipo `abc123._domainkey.paycontrol.pro`, valor
  `abc123.dkim.amazonses.com`;
- **1 MX** para `correo.paycontrol.pro`: valor `feedback-smtp.us-east-2.amazonaws.com`, prioridad 10;
- **1 TXT** para `correo.paycontrol.pro`: `"v=spf1 include:amazonses.com ~all"`.

Deja esa pestaña abierta o pulsa **Descargar conjunto de registros .csv**.

> **Si ya creaste la identidad con `soporte`:** en **Identidades → paycontrol.pro → pestaña
> Dominio MAIL FROM personalizado → Editar**, cambia `soporte` por `correo` y guarda. Los registros
> MX y TXT pasan a ser para `correo.paycontrol.pro`. (Si prefieres dejar `soporte`, funciona igual:
> usa `soporte` donde abajo dice `correo`.)

## Paso 4 — Poner esos registros en Cloudflare (10 min)

En otra pestaña: <https://dash.cloudflare.com> → `paycontrol.pro` → **DNS → Records → Add record**.
Por cada registro de SES:

| Tipo | Name (en Cloudflare) | Content | Proxy |
|---|---|---|---|
| CNAME | `abc123._domainkey` (lo que va antes de `.paycontrol.pro`) | `abc123.dkim.amazonses.com` | **DNS only** (nube gris) |
| CNAME | el segundo | su valor | **DNS only** |
| CNAME | el tercero | su valor | **DNS only** |
| MX | `correo` | `feedback-smtp.us-east-2.amazonaws.com`, prioridad `10` | — |
| TXT | `correo` | `v=spf1 include:amazonses.com ~all` | — |

Y uno más, que no pide SES pero sí los buzones de destino (Gmail y Outlook lo exigen ya):

| Tipo | Name | Content |
|---|---|---|
| TXT | `_dmarc` | `v=DMARC1; p=none; rua=mailto:fraypomarx@gmail.com` |

**Muy importante:** los CNAME de DKIM deben quedar en **DNS only** (nube gris). Con la nube
naranja, Cloudflare los oculta y SES nunca verifica el dominio.

Vuelve a SES → **Identidades → paycontrol.pro**. En unos minutos (a veces hasta unas horas) el
estado pasa a **Verificado** y DKIM a **Correcto**; te llega además un correo de Amazon.

## Paso 5 — Salir del *sandbox* (5 min + hasta 24 h de espera)

Una cuenta nueva de SES está en **sandbox**: solo puede enviar a direcciones verificadas (las del
paso 3) y 200 al día. Para enviar a cualquiera hay que pedirlo:

1. SES → menú izquierdo **Panel de la cuenta** → **Solicitar acceso de producción** (también puede
   aparecer como tarea en **Prepárese**).
2. **Tipo de correo**: **Transaccional**.
3. **URL del sitio web**: `https://paycontrol.pro`.
4. **Descripción del caso de uso** — copia este texto (en inglés, que es como lo revisan):

   > PayControl is an internal web application used by DP World Logistics Peru to manage cash
   > advance requests ("solicitudes de anticipo"). We send only transactional notifications to
   > authenticated users and their designated colleagues: confirmation when an advance is
   > registered, weekly reminders of pending invoices, and password setup links for authorized
   > users. Recipients are employees and customs agencies who are registered in the application;
   > there is no marketing, no purchased lists and no newsletter. Expected volume: about 900
   > emails per month, peaks of 500 per day. Bounces and complaints are handled by the SES
   > account-level suppression list, and every email states it is automatic. The domain
   > paycontrol.pro is verified with Easy DKIM, a custom MAIL FROM domain and a DMARC record.

5. **Contactos adicionales**: tu correo. **Idioma de contacto preferido**: el que prefieras.
6. Acepta la política de uso y **Enviar solicitud**.

AWS responde por correo, normalmente en menos de 24 horas. Si piden más información, pásame su
mensaje y te ayudo a contestar. Mientras tanto se puede probar todo con tus direcciones verificadas.

## Paso 6 — Las credenciales SMTP (5 min)

1. SES → menú izquierdo **Configuración de SMTP**. Comprueba el **Punto de conexión SMTP**:
   `email-smtp.us-east-2.amazonaws.com` (puerto **587**, STARTTLS).
2. **Crear credenciales de SMTP** → deja el nombre de usuario que propone → **Crear usuario**.
3. Aparecen el **nombre de usuario SMTP** (empieza por `AKIA…`) y la **contraseña SMTP**. **Solo se
   muestran esta vez**: pulsa **Descargar archivo .csv** y guárdalo en un sitio seguro.

   Son secretos: **no me los pases por el chat**. Van al `.env` (paso 7).

## Paso 7 — Configurar PayControl

En el `.env` de la raíz (`C:\Apps\Paycontrol\.env`), añade al final:

```properties
# Correo saliente por Amazon SES (docs/correo-ses.md)
MAIL_PROVIDER=SMTP
MAIL_SMTP_HOST=email-smtp.us-east-2.amazonaws.com
MAIL_SMTP_PORT=587
MAIL_SMTP_USUARIO=AKIA...el usuario del .csv...
MAIL_SMTP_CLAVE=...la contraseña del .csv...
MAIL_REMITENTE=notificaciones@paycontrol.pro
MAIL_REMITENTE_NOMBRE=PayControl · DP World Logistics
# A dónde van los correos en modo prueba y «Enviar ejemplo» (el remitente no tiene buzón)
MAIL_BUZON_PRUEBA=fraypomarx@gmail.com
```

Y recrea el backend:

```powershell
cd C:\Apps\Paycontrol
docker compose up -d --force-recreate backend
```

Para volver a Microsoft en cualquier momento basta `MAIL_PROVIDER=GRAPH` y recrear.

## Paso 8 — Probar y aprobar

1. **Sistema → Correos de registro → Enviar ejemplo**: llega a `fraypomarx@gmail.com` desde
   «PayControl · DP World Logistics <notificaciones@paycontrol.pro>», con el logo y la franja de
   prueba. En Gmail, **⋮ → Mostrar original**: `SPF: PASS`, `DKIM: PASS` con dominio
   `paycontrol.pro`, `DMARC: PASS`.
2. **Sigue en sandbox?** Solo llega a direcciones verificadas; es normal.
3. **Ya en producción:** registra un anticipo de prueba con el modo **Activo**. Comprueba con alguien
   de DP World que le llegó, **no en spam**, y si aparece la etiqueta **[EXTERNAL]** (aparecerá:
   es un remitente externo).
4. **Las listas `dpwl.*`**: pregunta a esas personas si recibieron el aviso. Si no, TI de DP World
   tiene que permitir remitentes externos en esas listas (o autorizar
   `notificaciones@paycontrol.pro`). Hasta entonces, se puede poner a las personas en lugar de la
   lista.
5. En SES → **Account dashboard**, los envíos aparecen en la gráfica; *Bounce* y *Complaint*
   deben quedarse cerca de 0 %.

## Opcional — recibir lo que llegue a `notificaciones@paycontrol.pro`

Cloudflare → `paycontrol.pro` → **Email → Email Routing** → **Get started** → dirección
`notificaciones`, destino `fraypomarx@gmail.com` → confirma el correo que te llega. Cloudflare añade
solo los registros MX del dominio raíz; no choca con los de SES, que están en `correo.paycontrol.pro`.
Así, si alguien responde a un aviso pese a todo, te enteras.
