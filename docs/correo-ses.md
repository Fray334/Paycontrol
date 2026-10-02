# Correo desde `notificaciones@paycontrol.pro` con Amazon SES

Decidido el 03/10/2026. PayControl deja de enviar con el token de Microsoft de una persona (la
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
PayControl ──SMTP (TLS)──▶ Amazon SES ──▶ buzones de DP World, agencias…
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

9. Arriba a la derecha, tu nombre de cuenta → **Security credentials** → **Multi-factor
   authentication (MFA)** → **Assign MFA device** → nombre `telefono`, tipo **Authenticator app** →
   escanea el QR con tu aplicación (la misma del TOTP de PayControl sirve) → escribe dos códigos
   seguidos → **Add MFA**.

**Que no haya sorpresas en la factura:**

10. Busca **Budgets** en la barra superior → **Create budget** → **Use a template** → **Monthly
    cost budget** → importe **5 USD** → tu correo en *Email recipients* → **Create budget**. Te avisa
    si algún mes se acerca a 5 USD (con este volumen no debería pasar de 1).

## Paso 2 — Elegir la región

Arriba a la derecha, junto a tu nombre, está el selector de región. Elige **US East (N. Virginia)
us-east-1** y no la cambies: todo lo de SES vive en una región, y si después miras en otra, parecerá
que no hay nada.

## Paso 3 — Dar de alta el dominio en SES (10 min + espera)

1. Busca **Amazon Simple Email Service** (o «SES») en la barra superior y ábrelo.
2. Si aparece **Get started**, sigue el asistente; si no, menú izquierdo **Configuration →
   Identities → Create identity**.
3. Primero, una **Email address**: escribe `fraypomarx@gmail.com` → **Create identity**. Te llega un
   correo de Amazon: pulsa el enlace. (Sirve para las pruebas mientras la cuenta está en *sandbox*.)
   Repite con `fray.poma@pucp.edu.pe` si quieres probar también ahí.
4. **Create identity** otra vez, ahora **Domain**: `paycontrol.pro`.
   - **Use a custom MAIL FROM domain**: márcalo y escribe `correo` (queda
     `correo.paycontrol.pro`). *Behavior on MX failure*: **Use default MAIL FROM domain**.
   - **Verifying your domain** → **Easy DKIM**, **RSA_2048_BIT**, *DKIM signatures* **Enabled**.
   - **Create identity**.
5. SES muestra una tabla **Publish DNS records** con:
   - **3 registros CNAME** (DKIM): nombre del tipo `abc123._domainkey.paycontrol.pro`, valor
     `abc123.dkim.amazonses.com`;
   - **1 MX** para `correo.paycontrol.pro`: `10 feedback-smtp.us-east-1.amazonses.com`;
   - **1 TXT** para `correo.paycontrol.pro`: `"v=spf1 include:amazonses.com ~all"`.

   Deja esa pestaña abierta (o pulsa **Download .csv record set**).

## Paso 4 — Poner esos registros en Cloudflare (10 min)

En otra pestaña: <https://dash.cloudflare.com> → `paycontrol.pro` → **DNS → Records → Add record**.
Por cada fila de la tabla de SES:

| Tipo | Name (en Cloudflare) | Content | Proxy | 
|---|---|---|---|
| CNAME | `abc123._domainkey` (lo que va antes de `.paycontrol.pro`) | `abc123.dkim.amazonses.com` | **DNS only** (nube gris) |
| CNAME | el segundo | su valor | **DNS only** |
| CNAME | el tercero | su valor | **DNS only** |
| MX | `correo` | `feedback-smtp.us-east-1.amazonses.com`, prioridad `10` | — |
| TXT | `correo` | `v=spf1 include:amazonses.com ~all` | — |

Y uno más, que no pide SES pero sí los buzones de destino (Gmail y Outlook lo exigen ya):

| Tipo | Name | Content |
|---|---|---|
| TXT | `_dmarc` | `v=DMARC1; p=none; rua=mailto:fraypomarx@gmail.com` |

**Muy importante:** los CNAME de DKIM deben quedar en **DNS only** (nube gris). Con la nube
naranja, Cloudflare los oculta y SES nunca verifica el dominio.

Vuelve a SES → **Identities → paycontrol.pro**. En unos minutos (a veces hasta unas horas) *Identity
status* pasa a **Verified** y *DKIM* a **Successful**. Te llega además un correo de Amazon.

## Paso 5 — Salir del *sandbox* (5 min + hasta 24 h de espera)

Una cuenta nueva de SES está en **sandbox**: solo puede enviar a direcciones verificadas (las tuyas
del paso 3) y 200 al día. Para enviar a cualquiera hay que pedirlo:

1. SES → **Account dashboard** → **Request production access** (o **Get set up → Request production
   access**).
2. **Mail type**: **Transactional**.
3. **Website URL**: `https://paycontrol.pro`.
4. **Use case description** — copia este texto (en inglés, que es como lo revisan):

   > PayControl is an internal web application used by DP World Logistics Peru to manage cash
   > advance requests ("solicitudes de anticipo"). We send only transactional notifications to
   > authenticated users and their designated colleagues: confirmation when an advance is
   > registered, weekly reminders of pending invoices, and password setup links for authorized
   > users. Recipients are employees and customs agencies who are registered in the application;
   > there is no marketing, no purchased lists and no newsletter. Expected volume: about 900
   > emails per month, peaks of 500 per day. Bounces and complaints are handled by the SES
   > account-level suppression list, and every email states it is automatic. The domain
   > paycontrol.pro is verified with Easy DKIM, a custom MAIL FROM domain and a DMARC record.

5. **Additional contacts**: tu correo. **Preferred contact language**: English (o Español si aparece).
6. Marca la casilla de la política de uso y **Submit request**.

AWS responde por correo, normalmente en menos de 24 horas. Si piden más información, pásame su
mensaje y te ayudo a contestar. Mientras tanto se puede probar todo con tus direcciones verificadas.

## Paso 6 — Las credenciales SMTP (5 min)

1. SES → menú izquierdo **SMTP settings**. Anota el **SMTP endpoint**:
   `email-smtp.us-east-1.amazonaws.com` (puerto **587**, STARTTLS).
2. **Create SMTP credentials** → deja el nombre de usuario que propone → **Create user**.
3. Aparecen el **SMTP user name** (empieza por `AKIA…`) y el **SMTP password**. **Solo se muestran
   esta vez**: pulsa **Download .csv file** y guárdalo en un sitio seguro.

   Son secretos: **no me los pases por el chat**. Van al `.env` (paso 7).

## Paso 7 — Configurar PayControl

En el `.env` de la raíz (`C:\Apps\Paycontrol\.env`), añade al final:

```properties
# Correo saliente por Amazon SES (docs/correo-ses.md)
MAIL_PROVIDER=SMTP
MAIL_SMTP_HOST=email-smtp.us-east-1.amazonaws.com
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
