# Deployment — VPS `srv1946733` (Hostinger KVM 2, 2 vCPU / 8 GB)

The whole app runs on one box as three containers, plus the manager SPA served as
static files by the same Caddy:

```
                      ┌─ /api/*, /actuator/*, /ws/* ──► app (Spring Boot :8080) ──► postgres :5432 (loopback only)
Internet ──► caddy ───┤
  (80/443, TLS)       └─ everything else ─────────────► static files at /srv/web (the salon-hub SPA)
```

* **Reverse proxy / TLS:** Caddy, automatic Let's Encrypt for `srv1946733.hstgr.cloud`. One origin for both the API and the manager website — the frontend calls `/api/**` same-origin, no CORS/mixed-content proxy hack needed (the old Vercel deploy used a serverless function for exactly that; the VPS doesn't need it).
* **App:** the fat jar from `Dockerfile`, `SPRING_PROFILES_ACTIVE=prod`, Serial GC, heap ≈ 60 % of a 1.5 GB container limit. Flyway runs on startup.
* **Frontend:** [`BooksyApp/salon-hub`](https://github.com/BooksyApp/salon-hub) — a Vite/React SPA. Its own CI builds it and `rsync`s the static `dist/` into `/opt/booksy/web` on the box; Caddy just serves that directory (`file_server` + SPA fallback to `index.html`). No container, no Node runtime on the VPS — a static build costs ~0 RAM/CPU, which is the point on a 2 vCPU / 8 GB box.
* **DB:** `postgres:16-alpine`, tuned for 8 GB, named volume `booksy_pgdata`, published only on `127.0.0.1:5432`.
* **No Redis** — `application-prod.yml` excludes the autoconfig; Caffeine is the cache.
* 2 GB swap, `ufw` limited to 22/80/443, docker json-file logs capped at 10 MB × 3.

Build happens in **GitHub Actions**, never on the VPS.

---

## 1. One-time VPS bootstrap

```bash
# from your laptop
scp deploy/bootstrap.sh root@179.198.199.40:/root/
ssh root@179.198.199.40
CI_DEPLOY_PUBKEY="ssh-ed25519 AAAA... booksy-ci" bash /root/bootstrap.sh
```

`bootstrap.sh` is idempotent. It installs Docker + the compose plugin, adds swap, locks the firewall, creates the `deploy` user (in the `docker` group) and `/opt/booksy`, installs the nightly `pg_dump` cron and a `booksy.service` systemd unit, and pulls `docker-compose.prod.yml` / `Caddyfile` / `backup.sh` into `/opt/booksy`.

Then set the secrets and start it:

```bash
sudo -iu deploy
cd /opt/booksy
cp .env.example .env && chmod 600 .env
nano .env          # REQUIRED: POSTGRES_PASSWORD, JWT_SECRET
                   #   openssl rand -base64 32   → POSTGRES_PASSWORD
                   #   openssl rand -base64 48   → JWT_SECRET
                   # CORS_ALLOWED_ORIGINS: leave as the hstgr host until a frontend exists
docker login ghcr.io          # only if the GHCR package is private (see step 3)
systemctl start booksy        # == docker compose -f docker-compose.prod.yml up -d
```

Check: `curl -s https://srv1946733.hstgr.cloud/actuator/health` → `{"status":"UP"}`.
(First request waits ~20 s for the Let's Encrypt cert.)

> **If ACME fails** for `*.hstgr.cloud` — edit `/opt/booksy/Caddyfile`, add `tls internal` inside the site block, `docker compose ... up -d caddy`. Add a real domain later and revert.

---

## 2. GitHub Actions secrets & variables  (repo → Settings → Secrets and variables → Actions)

**Secrets:**

| Secret | Value |
|---|---|
| `VPS_HOST` | `179.198.199.40` |
| `VPS_USER` | `deploy` |
| `VPS_SSH_KEY` | the **private** key whose `.pub` went into `CI_DEPLOY_PUBKEY` above |

**Variables:**

| Variable | Value |
|---|---|
| `DEPLOY_ENABLED` | `true` — set this **after** step 1 is done. Until it exists, `deploy.yml` still runs `verify` + builds/pushes the image to GHCR, but skips the SSH deploy job (so a merge doesn't fail before the box is ready). |

`deploy.yml` uses the built-in `GITHUB_TOKEN` for GHCR — no PAT needed for a package owned by this repo.

---

## 3. GHCR image visibility

The image is `ghcr.io/booksyapp/booksy-backend`. After the first successful `deploy.yml` run, open the package (GitHub → org → Packages) and either:

* set it **public** (simplest — it is a compiled artifact, no secrets baked in), or
* keep it private and run `docker login ghcr.io` on the box once with a **read-only PAT** (classic PAT, scope `read:packages`), so `systemctl start booksy` / a manual `compose pull` works outside a CI run.

The CI deploy step logs in with the run's `GITHUB_TOKEN` each time, so **CI deploys work either way**.

---

## 4. Normal deploys

Merge to `main` → `deploy.yml` runs `mvn verify` → builds & pushes `:latest` + `:<sha>` to GHCR → SSHes in, `compose pull && up -d`, waits for `healthy`. ~3–5 min. A ~20–40 s request blip while the app container restarts is expected (single box, no rolling).

## 5. Rollback

```bash
sudo -iu deploy && cd /opt/booksy
docker images ghcr.io/booksyapp/booksy-backend        # find a good <sha>
sed -i 's/^IMAGE_TAG=.*/IMAGE_TAG=<sha>/' .env
docker compose -f docker-compose.prod.yml up -d app
```

Flyway is forward-only (`clean-disabled: true`); a rollback that needs a schema revert also needs a DB restore.

## 6. Backups & restore

Nightly `pg_dump` (custom format, gzipped) → `/var/backups/booksy/`, 7 kept, cron at 03:30. Also take a weekly Hostinger snapshot.

```bash
# restore
gunzip -c /var/backups/booksy/booksy_platform_YYYY-MM-DD_HHMM.dump.gz \
  | docker compose -f docker-compose.prod.yml exec -T postgres \
      pg_restore -U booksy -d booksy_platform --clean --if-exists --no-owner
```

## 7. Required env (`deploy/.env`)

| Key | Required | Note |
|---|---|---|
| `POSTGRES_PASSWORD` | ✅ | app refuses to start if blank |
| `JWT_SECRET` | ✅ | `JwtSecretGuard` rejects the dev default outside dev/test |
| `CORS_ALLOWED_ORIGINS` | ✅ | comma-sep HTTPS origins; defaults to the API host in `.env.example` |
| `POSTGRES_DB` / `POSTGRES_USER` | – | default `booksy_platform` / `booksy` |
| `IMAGE_TAG` | – | `latest`, or a `<sha>` for rollback |
| `STRIPE_ENABLED` + keys | – | off by default (checkout → mock, webhook → 400) |
| `SMTP_*` | – | unset → notification emails are logged, not sent |

## 8. Ops one-liners

```bash
cd /opt/booksy
docker compose -f docker-compose.prod.yml ps
docker compose -f docker-compose.prod.yml logs -f app
docker stats --no-stream
free -h ; df -h /
```

## 9. Frontend (`BooksyApp/salon-hub`)

Deployed independently, by its own repo's CI — nothing here needs to change when it
deploys, and vice versa.

* `bootstrap.sh` creates `/opt/booksy/web` (owned by `deploy`) and this repo's Caddyfile
  already serves it — no action needed here for a fresh box.
* Its `deploy.yml`: `npm ci && npm run build` → `rsync -a --delete dist/ deploy@<VPS>:/opt/booksy/web/`. Static files only; no container, no restart — Caddy reads the directory fresh on every request.
* Reuses the **same SSH deploy key** pattern as this repo, but as *that* repo's own secrets (`VPS_HOST`, `VPS_USER=deploy`, `VPS_SSH_KEY`) — generate a separate key (or reuse this one's public half on the `deploy` user, which already accepts it) and set the three secrets on `BooksyApp/salon-hub`.
* Rollback: `rsync` a previous build's `dist/` back up, or keep the last few builds as CI artifacts and re-sync one.
