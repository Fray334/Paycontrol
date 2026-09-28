# Despliegue en la nube

Preparado el 28/09/2026. PayControl pasa del equipo local a un servidor en la nube, con un dominio
propio y HTTPS, sin cambiar nada de cómo funciona.

## Qué se monta y por qué

```
Usuario ──HTTPS──▶ Cloudflare (dominio, certificado, protección)
                        │  túnel saliente, cifrado
                        ▼
                 Servidor Linux (Docker Compose)
                   cloudflared ─▶ frontend (nginx) ─▶ backend (Java) ─▶ PostgreSQL
```

- **Un servidor virtual con Docker Compose**: el mismo `docker-compose.yml` que en local, más
  `docker-compose.prod.yml`. Lo probado aquí es lo que corre allí.
- **Cloudflare delante, con un túnel** (`cloudflared`): el servidor no abre ningún puerto a
  Internet salvo SSH. El túnel sale del servidor hacia Cloudflare, así que la IP del servidor no
  se publica y el certificado HTTPS lo pone Cloudflare, sin renovar nada a mano.
- **Por qué no Vercel ni solo Cloudflare**: los dos ejecutan JavaScript o contenedores
  efímeros sin disco. El backend es Java, corre tareas programadas todo el día (sincronización,
  avisos, envío a Costos) y usa PostgreSQL con estado propio: necesita un proceso que corra siempre
  y un disco. Cloudflare sí sirve para el dominio, el HTTPS y el túnel.

Tamaño medido el 28/09: la aplicación usa ~520 MB de memoria y la base pesa 50 MB (7 MB un
respaldo comprimido). Con **2 vCPU, 4 GB de RAM y 40 GB de disco** sobra, con margen para compilar
en el propio servidor.

## Dónde alojarlo: comparación de costo

Precios de referencia para 2 vCPU / 4 GB en septiembre de 2026. **Confírmalos en la página de cada
proveedor al contratar**: cambian.

| Proveedor | Servidor | Aprox. al mes | Comentario |
|---|---|---|---|
| **Hetzner Cloud** (recomendado) | CX22 en Alemania/Finlandia, o CPX21 en Ashburn (EE. UU.) | 5–10 USD | El más barato con calidad de centro de datos; factura por hora con tope mensual |
| DigitalOcean | Droplet 4 GB | ~24 USD | Muy sencillo; más caro por lo mismo |
| AWS Lightsail | 4 GB (región São Paulo o Virginia) | ~24 USD | Útil si DP World prefiere AWS |
| Azure | B2s | ~35 USD | Útil si TI exige Microsoft |
| Oracle Cloud «Always Free» | ARM 4 núcleos / 24 GB | 0 USD | Gratis, pero reclama instancias que considera ociosas y el alta suele fallar: no para producción |

**Costo total con Hetzner**: servidor 5–10 USD + respaldos del proveedor (+20 %) + IPv4
(~0,6 USD) ≈ **7–13 USD al mes**, más el dominio (~10 USD al año). Cloudflare, el túnel y el
certificado: 0.

Latencia: Lima–Ashburn ronda 110 ms y Lima–Alemania 220 ms. Para formularios no se nota; si el
precio es igual, elige Ashburn.

## Lo que hace falta de tu parte

| Qué | Para qué |
|---|---|
| Visto bueno de DP World (TI o tu jefatura) para alojar los datos en esa nube | Son datos financieros y personales de la empresa |
| Una **tarjeta** con compras internacionales por Internet habilitadas | Dominio y servidor |
| Cuenta de **Cloudflare** y un **dominio** (pasos 1 y 2) | Dirección, HTTPS y túnel |
| Cuenta en **Hetzner Cloud** (paso 3) | El servidor |
| 30 minutos sin uso de PayControl para el corte | Pasar la base del equipo al servidor |

Los secretos (`.env` y `secrets/`) ya están en tu equipo y se copian al servidor por SSH, nunca por
git.

## Antes de desplegar, ya resuelto

- **IP real de los usuarios**: nginx la toma de Cloudflare en producción (`DETRAS_DE_CLOUDFLARE`).
  Sin esto, todos compartirían la IP del túnel y el límite por IP los frenaría juntos.
- **Corte a los 100 s de Cloudflare**: una lectura de facturas larga puede pasar de ahí. El
  formulario manda una clave por intento y el servidor no registra dos veces el mismo anticipo si
  el usuario reintenta (tabla `idempotency_key`); el mensaje del corte explica qué hacer.
- **Tamaño de los envíos**: el formulario ya no deja juntar más de 80 MB (el límite del backend;
  Cloudflare admite 100 MB).
- **Memoria**: el backend tiene un tope de 1,5 GB para no dejar sin sitio a PostgreSQL.
- **Prueba de humo de extremo a extremo** (`e2e/`): de solo lectura, sirve contra producción
  después de cada despliegue.

## Paso a paso

### 1. Cuenta de Cloudflare

1. Entra a <https://dash.cloudflare.com/sign-up>, escribe tu correo y una contraseña y pulsa
   **Sign up**. Abre el correo de verificación y confirma.
2. Activa la verificación en dos pasos: arriba a la derecha, el icono de persona → **My Profile →
   Authentication → Two-Factor Authentication → Set up**, y escanea el QR con tu aplicación de
   autenticación. Guarda los códigos de recuperación.
3. Añade el medio de pago: menú **Manage Account → Billing → Payment info → Add payment method**,
   con los datos de la tarjeta. Si el banco la rechaza, activa en su aplicación las compras
   internacionales por Internet y repite.

### 2. Comprar el dominio

Cloudflare vende los dominios a precio de costo (un `.com` ronda 10,50 USD al año) y los deja
configurados solos. No vende `.pe`; un `.com` sirve igual.

1. Menú lateral **Domain Registration → Register Domains**.
2. Escribe el nombre que quieres (por ejemplo `paycontrol-dpw`) y pulsa **Search**. Elige un `.com`
   disponible y pulsa **Purchase**.
3. **Registration term**: 1 año. **Auto renew**: activado, para que no caduque.
4. **Contact information**: tu nombre, dirección, teléfono (formato `+51.9XXXXXXXX`) y correo.
   Cloudflare los oculta en el WHOIS sin costo.
5. Revisa el importe, marca la aceptación de condiciones y pulsa **Complete purchase**.
6. Llega un correo de verificación de ICANN a la dirección de contacto: ábrelo y confirma **en los
   próximos 15 días**, o el dominio se suspende.
7. El dominio aparece en **Websites** como *Active*. La aplicación vivirá en
   `https://app.<tu-dominio>`.

Si prefieres un subdominio de DP World (`paycontrol.pe.dpworld.com`), eso lo decide TI: el túnel
exige que la zona esté en una cuenta de Cloudflare. Con dominio propio no dependes de nadie.

### 3. Cuenta de Hetzner y servidor

1. **Clave SSH** en tu equipo (PowerShell): `ssh-keygen -t ed25519 -C paycontrol`. Pulsa Enter para
   la ruta y pon una frase de paso. La parte pública queda en `C:\Users\<tú>\.ssh\id_ed25519.pub`;
   ábrela con el Bloc de notas cuando la pida el paso 5.
2. **Cuenta**: <https://accounts.hetzner.com/signUp>. Escribe tu correo y confírmalo; completa
   nombre y dirección reales. Hetzner puede pedir una foto del documento de identidad para activar
   cuentas nuevas: es normal. Medio de pago: tarjeta o PayPal. La activación puede tardar desde
   minutos hasta un día.
3. **Verificación en dos pasos**: <https://accounts.hetzner.com> → **Security → Two-factor
   authentication**.
4. <https://console.hetzner.cloud> → **New project** → nombre `PayControl` → ábrelo.
5. **Security → SSH keys → Add SSH key**: pega el contenido del `.pub` y ponle nombre.
6. **Firewalls → Create Firewall**: nombre `paycontrol`. Deja en *Inbound* solo **TCP 22** (SSH) e
   ICMP; borra cualquier otra regla. *Outbound* queda abierto (el túnel sale por ahí).
7. **Servers → Add Server**:
   - **Location**: Ashburn (o Nuremberg/Falkenstein si ahí es más barato).
   - **Image**: Ubuntu 24.04.
   - **Type**: Shared vCPU, x86, **2 vCPU / 4 GB** (CX22 o CPX21, según la ubicación).
   - **Networking**: IPv4 e IPv6 públicas.
   - **SSH keys**: marca la tuya.
   - **Firewalls**: marca `paycontrol`.
   - **Backups**: activado (copia diaria del disco entero, +20 %).
   - **Name**: `paycontrol`. Revisa el precio mensual abajo a la derecha y pulsa **Create & Buy
     now**.
8. Copia la **IPv4** del servidor y entra desde PowerShell: `ssh root@<IP>` (la primera vez escribe
   `yes`).

### 4. Preparar el servidor

Copia y pega en la sesión SSH:

```bash
apt update && apt -y upgrade
apt -y install unattended-upgrades git
curl -fsSL https://get.docker.com | sh
# 2 GB de memoria de intercambio: compilar el backend con Maven necesita margen
fallocate -l 2G /swapfile && chmod 600 /swapfile && mkswap /swapfile && swapon /swapfile
echo '/swapfile none swap sw 0 0' >> /etc/fstab
timedatectl            # debe decir "System clock synchronized: yes"
docker --version
```

### 5. Código en el servidor

El repositorio es privado: el servidor entra con una clave de solo lectura.

1. En el servidor: `ssh-keygen -t ed25519 -f ~/.ssh/github -N ""` y `cat ~/.ssh/github.pub`.
2. GitHub → repositorio **Paycontrol → Settings → Deploy keys → Add deploy key**: título
   `servidor`, pega la clave y **no** marques «Allow write access».
3. En el servidor:

   ```bash
   printf 'Host github.com\n  IdentityFile ~/.ssh/github\n' >> ~/.ssh/config
   git clone git@github.com:Fray334/Paycontrol.git /opt/paycontrol
   ```

### 6. Túnel de Cloudflare

1. Cloudflare → **Zero Trust**. La primera vez pide un nombre de equipo y elegir plan: el **Free**
   (puede pedir la tarjeta aunque el costo sea 0).
2. **Networks → Tunnels → Create a tunnel → Cloudflared**. Nombre: `paycontrol` → **Save tunnel**.
3. En «Install and run a connector» copia **solo el token** (la cadena larga tras `--token`). No
   instales nada: el túnel corre en un contenedor.
4. **Next → Public hostname**: *Subdomain* `app`, *Domain* el tuyo, *Service* **HTTP** y
   `frontend:8080` → **Save**.
5. En **Security → Bots**, deja **Bot Fight Mode desactivado**: puede frenar las llamadas de la
   propia aplicación.

### 7. Secretos y configuración

Desde tu equipo (PowerShell, en `C:\Apps\Paycontrol`):

```powershell
scp .env root@<IP>:/opt/paycontrol/.env
scp -r secrets root@<IP>:/opt/paycontrol/
```

En el servidor, edita `/opt/paycontrol/.env` (`nano /opt/paycontrol/.env`; guardar con Ctrl+O,
salir con Ctrl+X):

```properties
APP_URL=https://app.<tu-dominio>
CORS_ALLOWED_ORIGINS=https://app.<tu-dominio>
CLOUDFLARE_TUNNEL_TOKEN=<el token del paso 6>
```

y protégelo: `chmod 600 /opt/paycontrol/.env && chmod -R go-rwx /opt/paycontrol/secrets`.

En **Firebase → Authentication → Settings → Authorized domains → Add domain**:
`app.<tu-dominio>`.

### 8. Prueba en seco (sin datos, sin Microsoft)

Se comprueba el servidor, el túnel y el dominio **sin** arrancar el backend: no debe usar los
tokens de Microsoft mientras el equipo local sigue usándolos.

```bash
cd /opt/paycontrol
docker compose -f docker-compose.yml -f docker-compose.prod.yml up -d --build db frontend cloudflared
```

Abre `https://app.<tu-dominio>`: la pantalla de acceso con candado HTTPS. Entrar todavía no
funciona, porque el backend está parado.

### 9. El corte

Los refresh tokens de Microsoft **rotan**: si el equipo local y el servidor los usan a la vez,
Microsoft anula la familia entera. Por eso el orden es estricto.

1. Avisa a los usuarios de la media hora sin servicio.
2. **En tu equipo**, para el backend y saca la base:

   ```powershell
   docker compose stop backend
   docker compose exec -T db pg_dump -U paycontrol -d paycontrol -Fc -f /tmp/corte.dump
   docker compose cp db:/tmp/corte.dump C:\Apps\paycontrol-corte.dump
   scp C:\Apps\paycontrol-corte.dump root@<IP>:/root/
   ```

3. **En el servidor**, carga la base y arranca todo:

   ```bash
   cd /opt/paycontrol
   docker compose cp /root/paycontrol-corte.dump db:/tmp/corte.dump
   docker compose exec -T db pg_restore -U paycontrol -d paycontrol --clean --if-exists /tmp/corte.dump
   docker compose -f docker-compose.yml -f docker-compose.prod.yml up -d --build
   docker compose logs -f backend      # esperar "Started PaycontrolApplication"; Ctrl+C
   ```

4. **En tu equipo**, apaga el resto para que nada vuelva a arrancar el backend local:
   `docker compose stop`. **No** borres el volumen (`down -v`): es la vuelta atrás.
5. Borra las copias del volcado (`C:\Apps\paycontrol-corte.dump` y `/root/paycontrol-corte.dump`):
   llevan los tokens y datos personales.

**Vuelta atrás**: si el servidor no consigue hablar con Microsoft (log con `invalid_grant` o
`AADSTS…`, por ejemplo porque DP World bloquea accesos desde IPs de nubes), para su backend y
vuelve a arrancar el local con `docker compose up -d`. Si el servidor no llegó a renovar ningún
token, el local sigue siendo válido.

### 10. Respaldos y vigilancia

```bash
chmod +x /opt/paycontrol/scripts/respaldo.sh
/opt/paycontrol/scripts/respaldo.sh           # uno de prueba
crontab -e    # añade:  30 7 * * * /opt/paycontrol/scripts/respaldo.sh >> /var/log/paycontrol-respaldo.log 2>&1
```

(07:30 UTC son las 02:30 de Lima.) Guarda 14 días en `/var/backups/paycontrol`, además de la copia
diaria del disco de Hetzner.

**Aviso si se cae** (gratis): crea una cuenta en <https://uptimerobot.com> → **New monitor →
Keyword**, URL `https://app.<tu-dominio>/api/v1/publico/estado`, palabra clave
`"autenticacionOperativa":true`, cada 5 minutos, aviso a tu correo. Avisa si el servidor cae o si
el proveedor de identidad deja de funcionar.

### 11. Actualizar

```bash
cd /opt/paycontrol && git pull
docker compose -f docker-compose.yml -f docker-compose.prod.yml up -d --build
```

Después, desde tu equipo, la prueba de humo contra producción (ver `e2e/README.md`):

```powershell
cd C:\Apps\Paycontrol\e2e; $env:E2E_URL="https://app.<tu-dominio>"; npm test
```

## Aprobación

1. `https://app.<tu-dominio>` abre con candado; el certificado es de Cloudflare.
2. **La prueba de humo pasa entera contra producción** (`e2e/`, con la cuenta de prueba).
3. Entras con tu cuenta y tu TOTP; el contador del código coincide con el del teléfono.
4. Historial, bandejas y tablero muestran lo mismo que tenías en local.
5. La sincronización trae cambios de SharePoint (Administración → Sincronización).
6. Un anticipo de prueba se registra en SharePoint y llega su correo, con el botón apuntando al
   dominio nuevo.
7. Una agencia pide el enlace desde fuera de la red de DP World y el correo la lleva al dominio
   nuevo.
8. Al día siguiente hay un respaldo en `/var/backups/paycontrol` y UptimeRobot marca el monitor
   en verde.

## Pendiente después del despliegue

- **Turnstile** (captcha): se despliega sin él y se retoma después. Hace falta añadir el dominio
  nuevo al widget, `TURNSTILE_ENABLED=true` y reconstruir el frontend (fase F9 del plan).
- **Pruebas de extremo a extremo que escriben** (registrar, rendir, devolver): necesitan una lista
  de SharePoint de pruebas, porque la de trabajo dispara la aprobación real. Se piden a TI.
- **Credencial de Microsoft**: hoy son refresh tokens de una persona. Si esa cuenta cambia de
  contraseña o se desactiva, la sincronización se para. Lo sano es una App Registration de TI
  (`GRAPH_CREDENTIAL_MODE=CLIENT_CREDENTIALS`).
