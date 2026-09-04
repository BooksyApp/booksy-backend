#!/usr/bin/env bash
# One-time VPS setup for srv1946733 (Ubuntu 24.04). Idempotent — safe to re-run.
#
#   Run as root:   curl -fsSL <raw-url>/deploy/bootstrap.sh | bash
#   or:            scp deploy/bootstrap.sh root@179.198.199.40:  &&  ssh root@179.198.199.40 'bash bootstrap.sh'
#
# It: installs Docker + compose plugin, adds 2 GB swap, locks the firewall to
# 22/80/443, creates the `deploy` user + /opt/booksy, wires the backup cron and a
# systemd unit, and drops the compose + Caddy files in place. It does NOT create
# deploy/.env (secrets) or start the stack — do that manually once (see DEPLOY.md).

set -euo pipefail
REPO_RAW="${REPO_RAW:-https://raw.githubusercontent.com/BooksyApp/booksy-backend/main}"
APP_DIR=/opt/booksy
DEPLOY_USER=deploy

log() { printf '\n\033[1;36m==> %s\033[0m\n' "$*"; }

[ "$(id -u)" -eq 0 ] || { echo "run as root"; exit 1; }

log "apt base packages"
export DEBIAN_FRONTEND=noninteractive
apt-get update -qq
apt-get install -y -qq ca-certificates curl gnupg ufw ssh

log "swap (2 GB, if absent)"
if ! swapon --show | grep -q /swapfile; then
  fallocate -l 2G /swapfile
  chmod 600 /swapfile
  mkswap /swapfile
  swapon /swapfile
  grep -q '/swapfile' /etc/fstab || echo '/swapfile none swap sw 0 0' >> /etc/fstab
  sysctl -w vm.swappiness=10
  grep -q 'vm.swappiness' /etc/sysctl.conf || echo 'vm.swappiness=10' >> /etc/sysctl.conf
fi

log "Docker Engine + compose plugin"
if ! command -v docker >/dev/null; then
  install -m 0755 -d /etc/apt/keyrings
  curl -fsSL https://download.docker.com/linux/ubuntu/gpg -o /etc/apt/keyrings/docker.asc
  chmod a+r /etc/apt/keyrings/docker.asc
  echo "deb [arch=$(dpkg --print-architecture) signed-by=/etc/apt/keyrings/docker.asc] \
https://download.docker.com/linux/ubuntu $(. /etc/os-release && echo "$VERSION_CODENAME") stable" \
    > /etc/apt/sources.list.d/docker.list
  apt-get update -qq
  apt-get install -y -qq docker-ce docker-ce-cli containerd.io docker-buildx-plugin docker-compose-plugin
fi
systemctl enable --now docker

# Cap the docker journald noise / disk use globally too.
mkdir -p /etc/docker
[ -f /etc/docker/daemon.json ] || cat > /etc/docker/daemon.json <<'JSON'
{ "log-driver": "json-file", "log-opts": { "max-size": "10m", "max-file": "3" } }
JSON
systemctl restart docker

log "firewall (22 / 80 / 443 only)"
ufw allow OpenSSH
ufw allow 80/tcp
ufw allow 443/tcp
ufw --force enable

log "deploy user + ${APP_DIR}"
id -u "$DEPLOY_USER" >/dev/null 2>&1 || useradd --create-home --shell /bin/bash "$DEPLOY_USER"
usermod -aG docker "$DEPLOY_USER"
DEPLOY_HOME=$(getent passwd "$DEPLOY_USER" | cut -d: -f6)
# web/ holds the salon-hub SPA's static build — its own CI rsyncs into it directly.
mkdir -p "$APP_DIR" "$APP_DIR/web" "$DEPLOY_HOME/.ssh"
touch "$DEPLOY_HOME/.ssh/authorized_keys"
chmod 700 "$DEPLOY_HOME/.ssh"; chmod 600 "$DEPLOY_HOME/.ssh/authorized_keys"

if [ -n "${CI_DEPLOY_PUBKEY:-}" ]; then
  grep -qxF "$CI_DEPLOY_PUBKEY" "$DEPLOY_HOME/.ssh/authorized_keys" \
    || echo "$CI_DEPLOY_PUBKEY" >> "$DEPLOY_HOME/.ssh/authorized_keys"
  log "added CI deploy public key to ${DEPLOY_USER} authorized_keys"
else
  log "NOTE: set CI_DEPLOY_PUBKEY env (the ed25519 .pub) before running, or append it to"
  log "      ${DEPLOY_HOME}/.ssh/authorized_keys by hand."
fi

log "place compose + Caddyfile + backup script in ${APP_DIR}"
# raw.githubusercontent.com 404s for a PRIVATE repo — in that case scp the files up
# first (from a repo checkout):  scp deploy/{docker-compose.prod.yml,Caddyfile,backup.sh,.env.example} root@HOST:/opt/booksy/
MISSING=0
for f in docker-compose.prod.yml Caddyfile backup.sh .env.example; do
  dest="$APP_DIR/$f"
  if [ -s "$dest" ]; then
    log "  $f — already present, keeping it"
  elif curl -fsSL "$REPO_RAW/deploy/$f" -o "$dest" 2>/dev/null; then
    log "  $f — fetched"
  else
    log "  $f — NOT fetched (private repo?). scp it:  scp deploy/$f root@$(hostname -I | awk '{print $1}'):$APP_DIR/"
    rm -f "$dest"
    MISSING=1
  fi
done
[ -f "$APP_DIR/backup.sh" ] && chmod +x "$APP_DIR/backup.sh"
chown -R "$DEPLOY_USER:$DEPLOY_USER" "$APP_DIR"

log "nightly pg backup (03:30, keep 7)"
cat > /etc/cron.d/booksy-backup <<CRON
30 3 * * * $DEPLOY_USER cd $APP_DIR && ./backup.sh >> /var/log/booksy-backup.log 2>&1
CRON

log "systemd unit (booksy.service)"
cat > /etc/systemd/system/booksy.service <<UNIT
[Unit]
Description=Booksy backend (docker compose)
Requires=docker.service
After=docker.service network-online.target

[Service]
Type=oneshot
RemainAfterExit=yes
User=$DEPLOY_USER
WorkingDirectory=$APP_DIR
ExecStart=/usr/bin/docker compose -f docker-compose.prod.yml up -d --remove-orphans
ExecStop=/usr/bin/docker compose -f docker-compose.prod.yml down
TimeoutStartSec=0

[Install]
WantedBy=multi-user.target
UNIT
systemctl daemon-reload
systemctl enable booksy.service

cat <<DONE

────────────────────────────────────────────────────────────────────────
$([ "$MISSING" = 1 ] && printf 'FIRST: scp the missing files from a repo checkout, then re-run this script:\n  scp deploy/docker-compose.prod.yml deploy/Caddyfile deploy/backup.sh deploy/.env.example root@<HOST>:%s/\n\n' "$APP_DIR")Bootstrap done. Next (as the deploy user):

  sudo -iu $DEPLOY_USER
  cd $APP_DIR
  cp .env.example .env && chmod 600 .env && \$EDITOR .env   # fill POSTGRES_PASSWORD, JWT_SECRET
  docker login ghcr.io                                       # if the image package is private
  systemctl start booksy        # or: docker compose -f docker-compose.prod.yml up -d

Then https://srv1946733.hstgr.cloud/actuator/health should return {"status":"UP"}.
────────────────────────────────────────────────────────────────────────
DONE
