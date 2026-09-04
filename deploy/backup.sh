#!/usr/bin/env bash
# Nightly Postgres dump. Run from /opt/booksy (cron does `cd` first).
# Keeps the last 7 daily dumps in /var/backups/booksy.
set -euo pipefail

DIR=/var/backups/booksy
KEEP=7
STAMP=$(date +%F_%H%M)
COMPOSE="docker compose -f docker-compose.prod.yml"

mkdir -p "$DIR"

# shellcheck disable=SC1091
set -a; [ -f .env ] && . ./.env; set +a
DB=${POSTGRES_DB:-booksy_platform}
USER=${POSTGRES_USER:-booksy}

$COMPOSE exec -T postgres pg_dump -U "$USER" -d "$DB" --no-owner --format=custom \
  | gzip > "$DIR/${DB}_${STAMP}.dump.gz"

# prune
ls -1t "$DIR"/*.dump.gz 2>/dev/null | tail -n +$((KEEP + 1)) | xargs -r rm -f

echo "$(date -Is) backup ok: ${DB}_${STAMP}.dump.gz ($(du -h "$DIR/${DB}_${STAMP}.dump.gz" | cut -f1))"
