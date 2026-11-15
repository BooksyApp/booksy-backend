#!/usr/bin/env bash
# Downloads the DB-IP "IP to Country Lite" database (MMDB, free, CC BY 4.0, no account) into
# $GEOIP_DB_PATH (default ./geoip/dbip-country-lite.mmdb). The file is NOT in git.
# Run monthly (DB-IP publishes on the 1st); the backend re-opens it when it changes, no restart.
#   cron:  0 4 2 * *  GEOIP_DB_PATH=/srv/geoip/dbip-country-lite.mmdb /path/to/update-geoip.sh
# Attribution required by the licence: "IP data by DB-IP" (shown in the booqi-web footer).
set -euo pipefail
DEST="${GEOIP_DB_PATH:-$(cd "$(dirname "$0")/.." && pwd)/geoip/dbip-country-lite.mmdb}"
mkdir -p "$(dirname "$DEST")"
TMP="$(mktemp)"; trap 'rm -f "$TMP" "$TMP.gz"' EXIT
for offset in 0 1; do   # this month, else last month (the new file appears a day late sometimes)
  ym="$(date -u -v-"${offset}"m +%Y-%m 2>/dev/null || date -u -d "-${offset} month" +%Y-%m)"
  url="https://download.db-ip.com/free/dbip-country-lite-${ym}.mmdb.gz"
  if curl -fsSL --max-time 120 -o "$TMP.gz" "$url"; then
    gunzip -c "$TMP.gz" > "$TMP"
    [ "$(wc -c < "$TMP")" -gt 1000000 ] || { echo "downloaded file too small" >&2; exit 1; }
    mv "$TMP" "$DEST"; chmod 644 "$DEST"
    echo "GeoIP database ${ym} -> $DEST"; exit 0
  fi
done
echo "could not download DB-IP database" >&2; exit 1
