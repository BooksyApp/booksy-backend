# Security Review — `platform.security`, `platform.ratelimit`, `auth`, `invitation`

Scope: SecurityConfig, EdgeAuthenticationFilter, TenantAuthorizationFilter, JwtAuthFilter, PublicRoutes,
IdentityHeaderRequestWrapper, CachedBodyHttpServletRequest, RateLimitFilter, RateLimitProperties, the 13-file
auth module, InvitationController, plus CorsConfig and application.yml as they bear on these.

## JWT / secrets / crypto

1. [High] [SECURITY] application.yml:70 & EdgeAuthenticationFilter.java:53, JwtAuthFilter.java:39, JwtService.java:20 — The JWT signing secret defaults to the hardcoded, source-committed value `local-dev-only-secret-change-in-prod!!` in FOUR places. If `JWT_SECRET` is not set in prod, the app boots with a publicly-known HMAC key, so anyone can forge a token with `"role":"ADMIN"` and, via TenantAuthorizationFilter's ADMIN bypass, read/write every tenant's data. There is no fail-fast guard that refuses to start on the default secret.

2. [High] [SECURITY] JwtService.java:38-50 — Access tokens are signed but carry no `issuer`, `audience`, or `jti`, and nothing pins the algorithm at a policy level beyond `verifyWith(SecretKey)`. No revocation identifier means an issued access token cannot be invalidated before its 24h expiry (see #4, #6).

3. [Med] [SECURITY] JwtService.java:23 / application.yml:71 — Access-token lifetime is 24h (`86400000` ms). A stolen or leaked access token is usable for a full day with no way to revoke it, a large exposure window for a bearer token sent to browser and mobile clients.

4. [High] [SECURITY] EdgeAuthenticationFilter.java:100-118 — The edge filter validates only the JWT signature/expiry; it never checks whether the user is still active. AuthService can set `isActive=false`, but a deactivated (or compromised, or fired-staff) user's existing access token keeps passing edge auth and tenant auth for up to 24h. Deactivation is not enforced at the gate — only the rarely-called `/validate` endpoint checks `isActive`.

5. [Med] [SECURITY] AuthService.java:108-136 — Refresh-token rotation deletes the old token and issues a new one, but there is no reuse detection / token-family invalidation. A stolen refresh token that is replayed after the legitimate client already rotated simply fails silently; the thief and victim are not distinguished and the account is not locked, defeating the main benefit of rotation.

6. [Med] [FEATURE] AuthService.java:176-187 — Logout only deletes the presented refresh token; the corresponding access token stays valid until expiry. There is no access-token denylist, so "log out everywhere" / immediate session kill is impossible.

7. [Low] [SECURITY] JwtAuthFilter.java:49 — `Keys.hmacShaKeyFor(...)` is recreated on every request instead of cached (EdgeAuthenticationFilter caches it via double-checked locking). Minor CPU cost, but also means the app parses+verifies the JWT twice per request (Edge + JwtAuthFilter), doubling HMAC work.

## Rate limiting

8. [High] [SECURITY] RateLimitFilter.java:76-82 — For the API tier the bucket key is taken from `request.getHeader("X-User-Id")`, but this filter runs at order +10, BEFORE EdgeAuthenticationFilter (+20) wraps the request. So it reads the CLIENT-SUPPLIED, unverified `X-User-Id` header. An unauthenticated attacker can (a) evade per-user API rate limits by rotating fake user ids (fresh 100-burst bucket each), and (b) grief any victim: send requests with `X-User-Id: <victimId>` and no/invalid JWT — the limiter consumes the victim's bucket *before* edge auth 401s the request, letting an attacker DoS a specific user into 429s. The class comment claims it avoids exactly this "forgeable header" problem but reintroduces it for the API tier.

9. [Med] [SECURITY] RateLimitFilter.java:37,60 — `buckets` is an unbounded `ConcurrentHashMap` with no eviction/TTL. Keys derive from spoofable `X-User-Id` (#8) and spoofable `X-Forwarded-For` (#10), so an attacker can mint unlimited distinct keys and exhaust JVM heap (memory-exhaustion DoS).

10. [Med] [SECURITY] RateLimitFilter.java:84-92 — `clientIp` trusts the first `X-Forwarded-For` value with no trusted-proxy allowlist. Any client can set `X-Forwarded-For` to a random/rotating value to completely bypass IP-based rate limiting on auth and public tiers (defeats the anti-brute-force limiter) and to poison IP-keyed logs.

11. [Med] [SECURITY] RateLimitProperties.java:15 — Auth tier is 5 req/s, burst 10, keyed by (spoofable) IP. Combined with #10 there is effectively no brute-force protection on `/api/auth/login`, and there is no per-account lockout or backoff anywhere (see #24).

## Tenant isolation / authorization

12. [Med] [SECURITY] InvitationController.java:117-124 — `PUT /api/invitations/{id}/accept` is matched by TenantAuthorizationFilter's `/api/invitations:invitations` mapping, which resolves the invitation's `business_id` and requires the caller to OWN that business. But an invitation is accepted by the *invited* person (a customer/prospect), who by definition does not own the business — so every legitimate acceptance is 403'd. Broken authorization logic for the accept flow (functional break, and suggests the endpoint's real authz model was never designed).

13. [Med] [SECURITY] TenantAuthorizationFilter.java:118-121 — Platform ADMIN (`X-User-Role: ADMIN`) is a blanket bypass of ALL tenant ownership. The entire safety of this rests on IdentityHeaderRequestWrapper stripping the client header (fine) AND on the JWT secret being secret (see #1). With the default secret, ADMIN is trivially forgeable → total data breach. Consider not overloading a single header-driven role with god-mode.

14. [Low] [SECURITY] TenantAuthorizationFilter.java:185-187 — `"SELECT business_id FROM " + table + " WHERE id = ?"` concatenates the table name into SQL. The table comes from `tenant.mappings` config (not user input), so not directly injectable today, but it is an unvalidated identifier in a string-built query; a config typo or future dynamic mapping turns it into injection. No allowlist of legal table names.

15. [Low] [SECURITY] TenantAuthorizationFilter.java:195-201 & InvitationController.java:62-68 — `ownsBusiness` / `authorizeBusinessAccess` return "allowed" when `owner_id` is NULL (unknown business), deferring to a 404 from the controller. If any resource row legitimately has a null `owner_id`, this becomes an authorization bypass rather than a 404. Fail-open on an ownership check is risky.

16. [Med] [SECURITY] InvitationController.java:83-98 — `create` reads `invitedBy` straight from the request body and trusts it as the inviting user id; it is never checked against the authenticated `X-User-Id`. A caller can attribute invitations to any user id. (Ownership of `businessId` is checked by the filter, so cross-tenant creation is blocked, but actor spoofing within/around it is not.)

17. [Low] [SECURITY] TenantAuthorizationFilter.java:138-141 — The filter buffers the entire request body into memory (`StreamUtils.copyToByteArray`) for every JSON POST/PUT/PATCH with an identity header, with no size cap, before any business logic runs. A large body (or many concurrent ones) is an easy memory-pressure vector.

## Auth service / login / registration

18. [Med] [SECURITY] AuthService.java:42-45 — Registration returns `409 "Email is already registered"`, a classic account-enumeration oracle: an attacker can probe which emails have accounts (rate-limited only by the spoofable IP limiter, #10-11).

19. [Med] [SECURITY] AuthService.java:59, User.java:23 — Email is stored and looked up verbatim with no normalization/case-folding. `User@x.com` and `user@x.com` are treated as different accounts (unique constraint is case-sensitive), enabling duplicate accounts and login/ownership confusion; downstream tenant checks key off the account row.

20. [Med] [FEATURE] AuthService.java:66, User.java:45-47 — `emailVerified` is set to `false` at registration but login never checks it. Email verification is collected but not enforced, so unverified/typo/hostile-email accounts have full access.

21. [Med] [SECURITY] AuthService.java:40,43,81,86,91,96 — Extensive PII logging: every registration and login attempt logs the raw email/phone at INFO, and failures log it at WARN ("wrong password for [email]"). This writes credentials-adjacent PII (and a map of who-has-an-account and who's-failing-login) into application logs — GDPR and log-exposure concern.

22. [Low] [SECURITY] JwtService.java:52 — On every access-token generation, INFO-logs the user email, role, and expiry. PII on the hot path; also aids correlation if logs leak.

23. [Low] [QUALITY] JwtService.java:90 — `isTokenValid` logs a WARN for every failed parse. An attacker sending garbage tokens can flood WARN logs (log-volume/cost DoS) and bury real warnings.

24. [Med] [FEATURE] AuthService.java:80-102 — No per-account lockout, throttling, or exponential backoff after repeated failed logins; the only defense is the (spoofable, IP-keyed) rate limiter. Distributed credential-stuffing is unmitigated.

25. [Low] [SECURITY] RegisterRequest.java:18-20 — Password policy is only `@Size(min=8)`: no complexity, no breach-list check, and no max length. BCrypt silently truncates at 72 bytes, so any characters past 72 are ignored without warning (users think they have a strong passphrase); no upper bound also permits oversized request bodies.

26. [Low] [SECURITY] PasswordEncoderConfig.java:18 — `new BCryptPasswordEncoder()` uses the default strength 10. For 2026 hardware, strength 12 (or Argon2/`DelegatingPasswordEncoder`) is the stronger default; also no upgrade-on-login strategy exists.

27. [Low] [QUALITY] AuthService.java:270-278 & 113,179 — `hashToken(null)` (a logout/refresh call with a missing `refreshToken` field, which the endpoints do not validate — see #28) triggers a NPE inside the try, wrapped as `RuntimeException` → 500 instead of 400.

28. [Low] [SECURITY] AuthController.java:188-194 — `/api/auth/logout` (and `/api/auth/refresh` for the map-based path) accept unvalidated bodies; `logout` reads `body.get("refreshToken")` with no `@Valid`/null check. Also, logout is fully public and only needs a refresh-token value, so anyone holding a leaked refresh token can revoke it (minor availability nuisance).

29. [Low] [QUALITY] AuthController.java:88-97 — The `/api/auth/login` alias wraps the call in `catch (Exception) → 401 with empty body`. Any server-side 500 (DB down, etc.) is masked as a 401, hiding real failures and confusing clients/monitoring.

## Config / CORS / headers / actuator

30. [Med] [SECURITY] application.yml:76 — CORS allowed origins include `http://${VPS_IP:187.124.190.92}` — a plaintext-HTTP production origin (and a hardcoded public IP in source). Bearer tokens travel to/from an `http://` origin; there is no channel-security/HTTPS enforcement (`requiresChannel`) anywhere in SecurityConfig.

31. [Low] [SECURITY] CorsConfig.java:51 — Uses `setAllowedOriginPatterns` (wildcard-capable) rather than `setAllowedOrigins`. Credentials are currently `false` so it's safe today, but if `allow-credentials` is ever flipped true with a pattern containing `*`, Spring will happily reflect origins with credentials — a footgun baked into the config shape.

32. [Low] [SECURITY] SecurityConfig.java:34-73 — No `.headers(...)` hardening (HSTS, CSP, Referrer-Policy, frame-options). Worse: EdgeAuth/RateLimit/Tenant filters short-circuit with 401/403/429 *before* the Spring Security chain runs, so those responses get none of Spring Security's default security headers either.

33. [Low] [SECURITY] SecurityConfig.java:46 & PublicRoutes.java:17 — `/ws/**` (WebSocket) is `permitAll` with no authentication at the edge. Any messaging/booking data or actions exposed over `/ws` are reachable unauthenticated; there is no visible per-message auth. Needs confirmation that the WS handshake authenticates independently.

34. [Low] [QUALITY] SecurityConfig.java:45 & application.yml:131 vs PublicRoutes.java:18 — `/actuator/info` is `permitAll` in SecurityConfig but management exposure only includes `health`, and PublicRoutes lists only `/actuator/health`. Inconsistent surface (info 404s), and the three sources of truth for "what's public" can drift.

35. [Low] [SECURITY] application.yml:133-134 — `management.endpoint.health.show-details: when-authorized` while `/actuator/health` is `permitAll`. Any authenticated user — including a low-trust CUSTOMER — can see health component details (DB/Redis/mail status), a minor infra-info leak.

36. [Low] [SECURITY] SecurityConfig.java:64 — `/api/public/**` is a blanket `permitAll`. Any controller mapped under `/api/public/**` is unauthenticated by default; a future endpoint placed there is silently exposed. The single `POST /api/public/bookings`→`authenticated` override shows how easy the trap is.

## Design / correctness of the filter stack

37. [Med] [QUALITY] JwtAuthFilter.java:36 — `JwtAuthFilter` is a `@Component` (so Spring Boot auto-registers it as a servlet filter) AND is explicitly added via `addFilterBefore(...)` in SecurityConfig. It is therefore wired into the chain twice; only `OncePerRequestFilter`'s per-request dedupe attribute saves it from running twice, and its ordering as an auto-registered plain filter (no `@Order`) is undefined relative to `FilterChainProxy`. Fragile.

38. [Low] [QUALITY] EdgeAuthenticationFilter.java:112-118 / JwtService.java:46 — The `businessId` claim is always `0` (AuthService.buildAuthResponse passes `null`), yet the token, comments, and downstream all pretend it's meaningful. Dead/misleading claim; anything that trusts `businessId` from the JWT is silently wrong.

39. [Low] [QUALITY] AuthService.java:235 — `buildAuthResponse` comment says businessId "is not yet stored on the User entity" — the whole tenant model relies on a separate `businesses.owner_id` lookup per request (TenantAuthorizationFilter) instead of a claim, adding a DB round-trip on every tenant-scoped request (PERF) that a verified `businessId` claim could avoid.

40. [Low] [QUALITY] RefreshTokenRepository.java:20 — `deleteByExpiresAtBefore` exists but is never invoked; expired refresh tokens (30-day TTL) accumulate in `refresh_tokens` forever with no scheduled cleanup. Unbounded table growth over time.

41. [Low] [SECURITY] InvitationController.java:73-78,102-131 — `getById`, `cancel`, `markSent`, `delete` return/emit full invitation rows (client_email, client_name — PII) and rely entirely on TenantAuthorizationFilter's path-regex resolution for authz. `delete` also ignores the affected-row count (returns 204 even when nothing was deleted), and every endpoint returns raw `SELECT *` maps, leaking whatever columns the table has (schema/PII over-exposure).
