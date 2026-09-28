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
  efímeros sin disco. El backend es Java y mantiene tareas programadas (sincronización, avisos,
  envío a Costos) y una base PostgreSQL con estado propio: necesita un proceso que corra siempre
  y un disco. Cloudflare sí sirve para el dominio, el HTTPS y el túnel.

Tamaño: la aplicación usa ~520 MB de memoria y la base pesa 50 MB (un respaldo comprimido,
7 MB). Con **2 vCPU, 4 GB de RAM y 40 GB de disco** sobra, y deja margen para compilar en el
propio servidor.

## Lo que hace falta de tu parte

| Qué | Para qué | Coste aproximado |
|---|---|---|
| Visto bueno de DP World (TI o tu jefatura) para alojar los datos en esa nube | Son datos financieros y personales de la empresa | — |
| Cuenta de **Cloudflare** (gratis) | Dominio, HTTPS y túnel | 0 |
| Un **dominio** (p. ej. `paycontrol-dpw.com`) | La dirección de la aplicación | ~10 USD/año |
| Cuenta en un **proveedor de servidores** (recomendado: Hetzner Cloud; alternativas: DigitalOcean, AWS Lightsail, Azure) | El servidor | 5–25 USD/mes |
| 30 minutos sin uso de PayControl para el corte | Pasar la base del equipo al servidor | — |

Lo que no hace falta pedir a nadie: los secretos (`.env` y `secrets/`) ya están en tu equipo y se
copian al servidor tal cual, por SSH, nunca por git.

## Paso a paso

### 1. Dominio en Cloudflare

1. Crea una cuenta en <https://dash.cloudflare.com/sign-up> y activa la verificación en dos pasos
   (My Profile → Authentication).
2. **Domain Registration → Register Domains**: busca el nombre, págalo con tarjeta. Queda en
   Cloudflare desde el primer momento, sin configurar DNS.
   - Si prefieres un subdominio de DP World (`paycontrol.pe.dpworld.com`), eso lo decide TI: el
     túnel exige que la zona esté en una cuenta de Cloudflare. Con dominio propio no dependes de
     nadie.
3. La aplicación vivirá en `https://app.<tu-dominio>` (o el nombre que prefieras).

### 2. Servidor

Ejemplo con Hetzner Cloud; en otro proveedor los pasos son equivalentes.

1. En tu equipo, crea una clave SSH (PowerShell): `ssh-keygen -t ed25519 -C paycontrol`.
   Pulsa Enter en todo y pon una frase de paso. La pública queda en
   `C:\Users\<tú>\.ssh\id_ed25519.pub`.
2. <https://console.hetzner.cloud> → nuevo proyecto → **Add Server**:
   - Ubicación: **Ashburn** (EE. UU. Este, la más cercana a Lima).
   - Imagen: **Ubuntu 24.04**.
   - Tipo: 2 vCPU / 4 GB (CPX21, CX22 o similar).
   - SSH key: pega el contenido del `.pub`.
   - Firewall: crea uno que solo admita **SSH (22)** de entrada.
3. Anota la IP y entra: `ssh root@<IP>`.
4. Prepara el servidor (copia y pega):

   ```bash
   apt update && apt -y upgrade
   apt -y install unattended-upgrades git
   curl -fsSL https://get.docker.com | sh
   timedatectl                       # "System clock synchronized: yes"
   mkdir -p /opt/paycontrol
   ```

### 3. Código en el servidor

1. En el servidor: `ssh-keygen -t ed25519 -f ~/.ssh/github -N ""` y `cat ~/.ssh/github.pub`.
2. En GitHub → repositorio **Paycontrol → Settings → Deploy keys → Add deploy key**: pega la
   clave, **sin** marcar «Allow write access» (solo lectura).
3. En el servidor:

   ```bash
   printf 'Host github.com\n  IdentityFile ~/.ssh/github\n' >> ~/.ssh/config
   git clone git@github.com:Fray334/Paycontrol.git /opt/paycontrol
   ```

### 4. Túnel de Cloudflare

1. Cloudflare → **Zero Trust** (la primera vez pide elegir el plan Free) → **Networks → Tunnels
   → Create a tunnel → Cloudflared**. Nombre: `paycontrol`.
2. Copia el **token** que aparece en el comando de instalación (la cadena larga después de
   `--token`). No instales nada: el túnel corre en un contenedor.
3. **Public hostname**: subdominio `app`, dominio el tuyo, servicio **HTTP** `frontend:8080`.

### 5. Secretos y configuración

Desde tu equipo (PowerShell, en `C:\Apps\Paycontrol`):

```powershell
scp .env root@<IP>:/opt/paycontrol/.env
scp -r secrets root@<IP>:/opt/paycontrol/
```

En el servidor, edita `/opt/paycontrol/.env` (`nano /opt/paycontrol/.env`):

```properties
APP_URL=https://app.<tu-dominio>
CORS_ALLOWED_ORIGINS=https://app.<tu-dominio>
CLOUDFLARE_TUNNEL_TOKEN=<el token del paso 4>
```

y protégelo: `chmod 600 /opt/paycontrol/.env && chmod -R go-rwx /opt/paycontrol/secrets`.

En **Firebase → Authentication → Settings → Authorized domains**, añade `app.<tu-dominio>`.

### 6. Prueba en seco (sin datos, sin Microsoft)

Antes del corte, se comprueba que el servidor, el túnel y el dominio funcionan **sin** tocar
Microsoft: el backend no debe arrancar con los tokens mientras el equipo local sigue usándolos.

```bash
cd /opt/paycontrol
docker compose -f docker-compose.yml -f docker-compose.prod.yml up -d --build db frontend cloudflared
```

Abre `https://app.<tu-dominio>`: debe aparecer la pantalla de acceso con candado HTTPS. (Entrar
todavía no funciona: el backend está parado.)

### 7. El corte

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
`AADSTS…`), para su backend y vuelve a arrancar el local con `docker compose up -d`. Si el
servidor no llegó a renovar ningún token, el local sigue siendo válido.

### 8. Respaldos

```bash
chmod +x /opt/paycontrol/scripts/respaldo.sh
/opt/paycontrol/scripts/respaldo.sh           # uno de prueba
crontab -e    # añade:  30 7 * * * /opt/paycontrol/scripts/respaldo.sh >> /var/log/paycontrol-respaldo.log 2>&1
```

(07:30 UTC son las 02:30 de Lima.) Guarda 14 días en `/var/backups/paycontrol`. Activa también
los respaldos automáticos del proveedor (en Hetzner, «Backups» del servidor, +20 %): cubren el
disco entero.

### 9. Actualizar

```bash
cd /opt/paycontrol && git pull
docker compose -f docker-compose.yml -f docker-compose.prod.yml up -d --build
```

## Aprobación

1. `https://app.<tu-dominio>` abre con candado; el certificado es de Cloudflare.
2. Entras con tu cuenta y tu TOTP; el contador del código coincide con el del teléfono.
3. Historial, bandejas y tablero muestran lo mismo que tenías en local.
4. La sincronización trae cambios de SharePoint (Administración → Sincronización).
5. Un anticipo de prueba se registra en SharePoint y llega su correo, con el botón apuntando al
   dominio nuevo.
6. Una agencia pide el enlace desde fuera de la red de DP World y el correo la lleva al dominio
   nuevo.
7. Desde fuera, `https://app.<tu-dominio>/actuator/health` no expone nada útil y nadie puede
   conectarse a la base: el servidor solo tiene abierto SSH.
8. Al día siguiente hay un respaldo en `/var/backups/paycontrol`.

## Pendiente después del despliegue

- **Turnstile** (captcha): se despliega sin él y se retoma después. Hace falta la site key del
  dominio nuevo, `TURNSTILE_ENABLED=true` y reconstruir el frontend.
- **Credencial de Microsoft**: hoy son refresh tokens de una persona. Si esa cuenta cambia de
  contraseña o se desactiva, la sincronización se para. Lo sano es una App Registration de TI
  (`GRAPH_CREDENTIAL_MODE=CLIENT_CREDENTIALS`).
