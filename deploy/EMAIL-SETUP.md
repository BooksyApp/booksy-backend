# Email delivery setup (#496)

Everything the product sends today is undeliverable. This is what has to be true
before an invitation actually arrives, in order. Steps 1 and 2 need a domain and
DNS access, so they are yours to do; the code side is already merged.

## Current state, measured 2026-09-06

| Check | `srv1946733.hstgr.cloud` |
|---|---|
| MX | none — the domain cannot receive mail |
| SPF | none |
| DKIM | no selector |
| DMARC | none |
| `notification.email.enabled` | `false` by default |
| Sender address | was `noreply@booksy.com` — a domain we do not own |

With no SPF, no DKIM and no DMARC, mail from this hostname is rejected or
spam-foldered by every major provider. The `booksy.com` sender made it worse: that
domain's SPF will never authorise our IP, and it impersonated another company.

## 1. Use a domain you own

SPF, DKIM and DMARC all key off the sending domain. `hstgr.cloud` is Hostinger's,
so this is blocked on the domain in #495. Everything below assumes `example.com`
is yours — substitute the real one.

## 2. Publish the DNS records

Records go on the sending domain. Hostinger's DNS panel manages `hstgr.cloud`
subdomain records today, so you already have a place to add them.

```
; SPF — one record only. If one already exists, merge, never add a second.
example.com.            TXT   "v=spf1 include:<provider-spf-host> -all"

; DKIM — the selector and key come from the provider's dashboard.
<selector>._domainkey.example.com.  TXT  "v=DKIM1; k=rsa; p=<public key>"

; DMARC — start at p=none and read reports for a week before tightening.
_dmarc.example.com.     TXT   "v=DMARC1; p=none; rua=mailto:dmarc@example.com; pct=100"

; MX — only if you want to receive replies. Transactional sending does not need it,
; but a no-reply address that bounces is worse than one that does not.
example.com.            MX    10 <provider mx host>
```

After the provider verifies the domain, move DMARC to `p=quarantine`, then `p=reject`.

## 3. Pick a transactional provider

`spring.mail.host` currently defaults to `smtp.gmail.com`. Gmail SMTP caps around
500 messages/day and is not a transactional service — appointment reminders will
hit that ceiling and get throttled. Use a provider that does transactional mail,
publishes DKIM keys, and reports bounces.

## 4. Set the environment

```bash
SMTP_HOST=<provider smtp host>
SMTP_PORT=587
SMTP_USERNAME=<provider username>
SMTP_PASSWORD=<provider password>       # never commit this
NOTIFICATION_FROM_EMAIL=noreply@example.com
NOTIFICATION_EMAIL_ENABLED=true
```

`NOTIFICATION_FROM_EMAIL` is **required** in the prod profile — the app now fails
to start without it, matching the existing CORS guard. There is no `booksy.com`
default left anywhere.

## 5. Verify

`NotificationSender` logs its own state at startup, so check the boot log first:

- `Email notifications are DISABLED` — `NOTIFICATION_EMAIL_ENABLED` is not `true`.
- `SMTP credentials are missing` — username or password is blank.
- `the sender address is '...@localhost'` — `NOTIFICATION_FROM_EMAIL` is unset.

Silence from all three means the configuration is complete. Then send one real
invitation to an external address you control and confirm it lands in the inbox,
not spam. Check the received message's headers show `spf=pass` and `dkim=pass`.

## What is already done in code

- The `noreply@booksy.com` default is gone from `application.yml` and from
  `NotificationSender`'s `@Value`.
- `application-prod.yml` requires `NOTIFICATION_FROM_EMAIL`; startup fails without it.
- `NotificationSender` reports a misconfiguration once at startup instead of
  failing silently once per message inside an `@Async` thread.
- Invitations are actually created now (staff and client), which they were not
  before — see salon-hub #55.

---

## booqi-web (the public site)

The site runs as its own container (`web`) behind the same Caddy. Two things have to be
set on the VPS before it is reachable:

1. **`deploy/.env`** — add the hostname it should answer on:

   ```
   PUBLIC_WEB_DOMAIN=booqi.app
   WEB_IMAGE_TAG=latest
   ```

   Leave `PUBLIC_WEB_DOMAIN` unset and the Caddyfile block simply never matches: the API
   and the manager app keep working, the site is just not served. That is the intended
   state until a domain exists.

2. **DNS** — an A record for that hostname pointing at the VPS. Caddy takes it from there
   and issues the certificate on first request.

Deploys come from the `booqi-web` repo's own pipeline, which only ever runs
`compose pull web && compose up -d web` — it does not touch the API or the database.
