# --- Etapa de compilacion -------------------------------------------------------------
FROM node:22-alpine AS build
WORKDIR /build

# Las dependencias van en una capa aparte para que un cambio en el codigo no obligue a
# reinstalarlas en cada construccion.
COPY package.json package-lock.json ./
RUN npm ci

COPY . .

# Vite incrusta las VITE_* en el bundle EN TIEMPO DE COMPILACION: tienen que llegar aqui,
# no al arrancar el contenedor. Si falta VITE_TURNSTILE_SITE_KEY el bundle sale sin captcha
# y el backend rechaza cada solicitud con 400 sin que el sintoma apunte al build.
#
# Que queden en el historial de la imagen no supone un problema: las cuatro son publicas por
# definicion —viajan dentro del propio bundle— y ninguna autoriza nada por si sola. Los
# secretos de verdad (service account de Firebase, tokens de Microsoft, clave de Gemini y la
# secret key de Turnstile) son del backend y no pasan por aqui.
ARG VITE_API_URL=""
ARG VITE_FIREBASE_API_KEY
ARG VITE_FIREBASE_AUTH_DOMAIN
ARG VITE_FIREBASE_PROJECT_ID
ARG VITE_FIREBASE_APP_ID
ARG VITE_TURNSTILE_SITE_KEY

# Falta una clave: se para aqui. Un bundle sin la configuracion de Firebase compila igual y
# falla mucho mas tarde, en el navegador y sin decir por que.
RUN for v in VITE_FIREBASE_API_KEY VITE_FIREBASE_AUTH_DOMAIN VITE_FIREBASE_PROJECT_ID VITE_FIREBASE_APP_ID; do \
      eval "valor=\$$v"; \
      if [ -z "$valor" ]; then \
        echo "ERROR: falta el argumento de construccion $v. Sin el, nadie podra iniciar sesion." >&2; \
        exit 1; \
      fi; \
    done; \
    if [ -z "$VITE_TURNSTILE_SITE_KEY" ]; then \
      echo "AVISO: se construye sin VITE_TURNSTILE_SITE_KEY. Solo sirve con TURNSTILE_ENABLED=false en el backend." >&2; \
    fi

RUN npm run build

# --- Etapa de ejecucion ---------------------------------------------------------------
FROM nginx:1.29-alpine

COPY --from=build /build/dist /usr/share/nginx/html
COPY nginx.conf /etc/nginx/conf.d/default.conf

# En produccion, detras del tunel de Cloudflare, la IP del usuario llega en CF-Connecting-IP y se
# conserva; en local se borra para que nadie se invente una. Ver el comentario en nginx.conf.
ARG DETRAS_DE_CLOUDFLARE=false
RUN if [ "$DETRAS_DE_CLOUDFLARE" = "true" ]; then \
      sed -i 's|proxy_set_header CF-Connecting-IP "";  # IP-CLIENTE|proxy_set_header CF-Connecting-IP $http_cf_connecting_ip;|' \
        /etc/nginx/conf.d/default.conf && \
      grep -q 'CF-Connecting-IP $http_cf_connecting_ip' /etc/nginx/conf.d/default.conf; \
    fi

# Nginx necesita escribir sus temporales y su PID; el contenedor se declara de solo lectura
# en docker-compose y esos directorios se montan como tmpfs.
EXPOSE 8080
