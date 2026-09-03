# Booksy Backend — Codebase Map

Spring Boot 3.1.5 modular monolith. Single Maven module, package-by-feature under `com.booksy`.

## 1. Git

- Current branch: `claude/slack-session-frmm1x`
- Recent commits:
  - `ce0f650` Merge pull request #3 from BooksyApp/claude/slack-session-duzn3q
  - `f8b123c` Add product-manager persona skill
  - `05025ee` Merge pull request #1 from BooksyApp/claude/slack-session-duzn3q
  - `fbbe10b` Add role persona skills for Booksy backend
  - `359a981` feat: replace the API gateway with servlet filters (Phase B)

## 2. Top-level layout & Maven structure

```
/pom.xml            single module (artifactId: booksy-backend), packaging jar
/README.md
/.gitignore
/db/legacy-migrations/   legacy per-service Flyway SQL (NOT on classpath)
/src/main/java/com/booksy/...
/src/main/resources/application.yml   (only config file)
/src/test/java/com/booksy/...
/.claude/            persona skills
```

- Exactly one `pom.xml` (no submodules), no `settings.xml`.
- Single source root: `src/main/java`.
- Main class: `com.booksy.BooksyApplication`.
- Key deps: spring-boot-starter web / webflux / websocket / security / data-jpa / jdbc / cache / data-redis / mail / actuator, Flyway, PostgreSQL + GCP postgres-socket-factory, Caffeine, JJWT, Stripe-java 25.3.0, Resilience4j, Bucket4j, Testcontainers (junit-jupiter + postgresql), ArchUnit 1.2.1.

## 3–4. Business modules (base package `com.booksy.<module>`)

Ten "real" feature modules plus several thin/placeholder ones.

### Substantial modules
| Module | pkg | Java files | Sub-packages |
|--------|-----|-----------:|--------------|
| booking | com.booksy.booking | 28 | model, dto, config, repository, exception, service, controller |
| catalog | com.booksy.catalog | 20 | model, dto, repository, exception, service, controller |
| auth | com.booksy.auth | 13 | model, dto, config, repository, service, controller |
| staff | com.booksy.staff | 11 | model, dto, config, repository, exception, service, controller |
| timeoff | com.booksy.timeoff | 9 | model, dto, config, repository, exception, service, controller |
| notification | com.booksy.notification | 7 | model, dto, repository, service, controller |
| hours | com.booksy.hours | 6 | model, dto, repository, service, controller |
| business | com.booksy.business | 2 | controller only (BusinessController, PublicStudioController) |

### Thin / placeholder modules (1 file each)
| Module | File |
|--------|------|
| invitation | InvitationController.java |
| payment | CommissionController.java |
| analysis | package-info.java (stub) |
| availability | package-info.java (stub) |
| client | package-info.java (stub) |
| onboarding | package-info.java (stub) |
| referral | package-info.java (stub) |
| sales | package-info.java (stub) |

## 5. Cross-cutting concerns

### Platform kernel — `com.booksy.platform` (10 files)
- `security/` — SecurityConfig, JwtAuthFilter, EdgeAuthenticationFilter, TenantAuthorizationFilter, PublicRoutes, IdentityHeaderRequestWrapper, CachedBodyHttpServletRequest
  - **Spring Security config: `com.booksy.platform.security.SecurityConfig`**
  - Note: recent work "replaced API gateway with servlet filters (Phase B)" — auth/tenant enforced via filter chain here.
- `web/` — CorsConfig
- `ratelimit/` — RateLimitFilter, RateLimitProperties (Bucket4j)

### Flyway
- Config in application.yml: `enabled: true`, `locations: classpath:db/migration`, single `flyway_schema_history` table, `baseline-on-migrate: false`.
- **No `src/main/resources/db/migration` directory exists yet** — the configured classpath location is currently empty.
- Legacy SQL lives under `/db/legacy-migrations/<service>/V*.sql` (auth, booking, business, business-hours, invitation, notification, service-catalog, staff, time-off) — these are NOT on the classpath. Migration consolidation appears in-progress.

### Config
- Single `src/main/resources/application.yml` (no per-profile yml files).

### Tests
- `src/test/java/com/booksy/platform/security/EdgeAuthenticationFilterTest.java` — the only test file present.
- Testcontainers (Postgres) and ArchUnit deps are declared in pom, but **no ArchUnit boundary test exists yet** (dependency present, no test class).

### Docker / CI
- No Dockerfile, no `.github/`, no CI workflow files anywhere in the repo.
