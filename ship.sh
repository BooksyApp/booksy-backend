#!/usr/bin/env bash
#
# Build here, push to GHCR, roll the API on the VPS.
#
# A script rather than four commands, because the docker line is long enough that a
# terminal wraps it and zsh then reads the second half as its own command.
#
# Only the `app` service is touched. Postgres, Caddy and the web container keep running;
# Caddy answers 502 on /api for the few seconds the container is restarting.
#
# Flyway runs inside the app on startup, so a migration lands as part of this. That is the
# reason the health wait below is long: a release with a migration in it takes longer to
# report healthy than one without, and killing the script early tells you nothing.
#
#   ./ship.sh
#
set -euo pipefail

HOST="${VPS_HOST:-root@srv1946733.hstgr.cloud}"
IMAGE="ghcr.io/booksyapp/booksy-backend"
TAG="manual-$(date +%Y%m%d-%H%M)"

cd "$(dirname "$0")"

# amd64 explicitly: this builds on a Mac and runs on an amd64 box.
echo "==> building $IMAGE:$TAG"
docker build --platform linux/amd64 -t "$IMAGE:latest" -t "$IMAGE:$TAG" .

echo "==> pushing"
docker push "$IMAGE:latest"
docker push "$IMAGE:$TAG"

echo "==> rolling $HOST"
ssh "$HOST" bash -s <<'REMOTE'
set -euo pipefail
# Without this the pull has failed with "lchown ... no such file or directory": the box
# accumulates image layers and containerd's snapshotter gets into a state a prune clears.
docker image prune -f >/dev/null
cd /opt/booksy
C="docker compose -f docker-compose.prod.yml"
$C pull app
# --force-recreate because the tag does not change, so compose otherwise reports
# "Running" and leaves the old container in place.
$C up -d --no-deps --force-recreate app

# Ninety attempts at five seconds: a release carrying a Flyway migration can take minutes
# on a large table, and a script that gives up first looks like a failed deploy.
for i in $(seq 1 90); do
  s=$(docker inspect -f '{{.State.Health.Status}}' booksy-app-1 2>/dev/null || echo starting)
  [ "$s" = "healthy" ] && { echo "api healthy"; exit 0; }
  sleep 5
done
echo "api did not become healthy — last logs:"
docker compose -f docker-compose.prod.yml logs --tail=80 app
exit 1
REMOTE

echo "==> done: https://srv1946733.hstgr.cloud/api/public/platform"
