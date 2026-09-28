#!/bin/sh
# Respaldo diario de la base de PayControl en el servidor (Linux). Ver docs/despliegue.md.
#
#   sudo crontab -e
#   30 2 * * * /opt/paycontrol/scripts/respaldo.sh >> /var/log/paycontrol-respaldo.log 2>&1
#
# Guarda 14 dias en /var/backups/paycontrol, FUERA del repositorio: el respaldo lleva los refresh
# tokens de Microsoft ya rotados (ms_credential) y datos personales, igual que la base.
#
# Restaurar (con el backend parado, para que nadie escriba a medias):
#   docker compose -f docker-compose.yml -f docker-compose.prod.yml stop backend
#   docker compose exec -T db pg_restore -U paycontrol -d paycontrol --clean --if-exists < ARCHIVO.dump
#   docker compose -f docker-compose.yml -f docker-compose.prod.yml start backend
set -eu

DIR_APP="$(cd "$(dirname "$0")/.." && pwd)"
DESTINO="${PAYCONTROL_RESPALDOS:-/var/backups/paycontrol}"
DIAS=14

mkdir -p "$DESTINO"
chmod 700 "$DESTINO"
ARCHIVO="$DESTINO/paycontrol-$(date -u +%Y%m%dT%H%M%SZ).dump"

cd "$DIR_APP"
# Formato propio de pg_dump: comprimido y restaurable tabla a tabla. Se escribe a un temporal y se
# renombra al terminar, para que un respaldo cortado nunca parezca bueno.
docker compose exec -T db pg_dump -U "${DB_USER:-paycontrol}" -d "${DB_NAME:-paycontrol}" -Fc > "$ARCHIVO.parcial"
mv "$ARCHIVO.parcial" "$ARCHIVO"
chmod 600 "$ARCHIVO"

find "$DESTINO" -name 'paycontrol-*.dump' -mtime +"$DIAS" -delete
echo "$(date -u +%FT%TZ) respaldo ok: $ARCHIVO ($(du -h "$ARCHIVO" | cut -f1))"
