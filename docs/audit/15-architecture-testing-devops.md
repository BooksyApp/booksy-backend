# Booksy Backend — Architecture / Testing / DevOps / Code-Quality Review

Spring Boot 3.1.5 modular monolith, single Maven module, 115 Java files, package-by-feature under `com.booksy`. Reviewed pom.xml, application.yml, BooksyApplication, platform/security, and samples across all modules.

Severity: CRIT / HIGH / MED / LOW. Category: ARCH / TESTING / DEVOPS / SECURITY / QUALITY / FEATURE.

## Findings

### Broken / incomplete migration from microservices (highest impact)

1. - [CRIT] [ARCH] src/main/java/com/booksy/booking/service/{ServiceCatalogClient,StaffClient,TimeOffClient,BusinessHoursClient,NotificationClient}.java — booking still talks to the other modules over HTTP via 5 WebClient "clients" pointing at dead microservice URLs (`http://staff-service`, `http://notification-service:8090`, `http://service-catalog-service`, `http://time-off-service`, `http://business-hours-service`). In a single-process monolith these hosts do not resolve. This is the unfinished "Phase C" from the README. Inter-module calls fail at runtime.

2. - [CRIT] [ARCH] src/main/java/com/booksy/booking/service/AvailabilityCalculationService.java:26-29,385-493 — the core availability/booking calculation is a reactive (`Mono`/`.block()`) pipeline built entirely on those 4 dead WebClient clients (`serviceCatalogClient.getServiceInfo`, `staffClient.getAllStaff`, `businessHoursClient.getBusinessHours`, `timeOffClient.getStaffTimeOff`). Booking availability is non-functional in the monolith; it should be direct bean calls to the catalog/staff/hours/timeoff services in-process.

3. - [HIGH] [DEVOPS] src/main/java/com/booksy/booking/service/*Client.java:21-25 — these clients read `@Value("${services.notification.url:...}")` etc., but `services.*` was deliberately deleted from application.yml (see yml header comment). Orphaned config keys → the code silently uses the non-resolvable defaults. Notifications are additionally swallowed (`.onErrorComplete().subscribe()` in NotificationClient), so booking confirmations/cancellations are dropped with no error surfaced.

4. - [CRIT] [DEVOPS] src/main/resources/application.yml:21-35 — Flyway is `enabled: true` with `locations: classpath:db/migration`, but `src/main/resources/db/migration` does not exist (empty classpath location) while 21 legacy SQL files sit under `db/legacy-migrations/` off the classpath. Combined with `jpa.hibernate.ddl-auto: validate`, the app cannot start against a fresh DB: Flyway creates nothing, then Hibernate `validate` fails on the empty schema. The unified baseline is still TODO (README + all three persona skills). The app is currently non-runnable.

### Module boundaries (unenforced)

5. - [HIGH] [TESTING] (repo-wide) — README and tech-lead skill claim "module boundaries enforced by an ArchUnit test: no module may reach into another except through its `api` package." No ArchUnit test class exists anywhere; the archunit-junit5 dependency (pom.xml:82) is declared but unused. Boundaries are entirely unenforced.

6. - [HIGH] [ARCH] (repo-wide) — There are zero `api` packages in the codebase (no `com.booksy.*/api` directory). The documented boundary contract has no implementation; modules have no published surface to depend on. The de-facto integration mechanism is shared-database raw SQL (below), which is the opposite of the stated design.

7. - [MED] [ARCH] booking/business/payment/invitation controllers use JdbcTemplate to query other modules' tables directly (e.g. AnalyticsController.java:349-357 `SELECT ... FROM appointments`, PublicStudioController raw ResultSet over services/staff tables). Cross-module data access goes through the shared schema by raw SQL rather than any module API — an ArchUnit rule could never catch this because it bypasses Java package imports entirely. Table-level coupling makes the "modules" non-separable.

### Testing (near-zero coverage)

8. - [CRIT] [TESTING] src/test/java — exactly ONE test file exists: `platform/security/EdgeAuthenticationFilterTest.java`. 114 of 115 production classes have no tests. Modules with ZERO tests: auth, booking, catalog, staff, hours, timeoff, business, notification, payment, invitation, and all of platform except EdgeAuthenticationFilter. No service-layer, controller, repository, or integration tests at all.

9. - [HIGH] [TESTING] pom.xml:80-81 — Testcontainers (junit-jupiter + postgresql) declared but never used; no `@SpringBootTest`, `@Testcontainers`, or `@Container` anywhere in src/test. There is not a single test that boots the Spring context, so wiring/config regressions (e.g. the broken Flyway/ddl-auto startup, dead WebClient beans) are invisible to the build.

10. - [MED] [TESTING] (repo-wide) — No test covers the money/tax/discount arithmetic in SalesController / PaymentConfirmationController despite it being financial logic done in `double` (see #16). Highest-risk code is completely untested.

### DevOps / CI / packaging

11. - [HIGH] [DEVOPS] (repo-wide) — No CI: no `.github/`, no workflow files, no pipeline of any kind. Nothing runs `mvn verify`, compiles, or executes the single test on push.

12. - [HIGH] [DEVOPS] (repo-wide) — No containerization: no Dockerfile, no docker-compose, no buildpacks/Jib config, despite Cloud SQL socket-factory + Redis deps implying a GCP deployment. The README references a compose file that is not in the repo.

13. - [MED] [DEVOPS] (repo-wide) — No Maven wrapper (`mvnw`/`.mvn/wrapper`); README instructs building with system `mvn`. Build is not version-pinned/reproducible across machines/CI.

14. - [MED] [DEVOPS] src/main/resources/application.yml — Single config file, no Spring profiles (no `application-dev.yml` / `application-prod.yml`). Dev, staging, prod diverge only through env vars with permissive defaults; no profile-scoped hardening (e.g. show-sql, ddl-auto, log levels) is possible.

15. - [MED] [DEVOPS] src/main/resources/application.yml — No graceful shutdown (`server.shutdown: graceful` + `spring.lifecycle.timeout-per-shutdown-phase`), no HikariCP pool tuning (`spring.datasource.hikari.*`), no HTTP/JDBC timeouts, and no WebClient response timeouts. In-flight bookings/payments can be cut off on redeploy; a stalled DB or Stripe call has no bound.

### Code quality

16. - [HIGH] [QUALITY] src/main/java/com/booksy/booking/controller/SalesController.java:164-248, PaymentConfirmationController.java:43-88 — Money is computed in `double` (subtotal, discount, tip, tax, split cash/card, change). IEEE-754 rounding corrupts currency; totals and change can be off by cents. Entities correctly use BigDecimal (19 files), but the checkout/sales controllers convert to `double` and back. Financial math must be BigDecimal end-to-end.

17. - [HIGH] [QUALITY] SalesController.java / PaymentConfirmationController.java / AnalyticsController.java — Fat controllers: request bodies are untyped `Map<String,Object>` parsed with hand-rolled `toDouble/toInt/toLong/toDoubleOrNull` helpers (duplicated across all three files), business logic + raw JdbcTemplate SQL inline in the controller. No DTOs, no bean validation on these endpoints. BookingController is 572 LOC. Logic belongs in a service layer with validated DTOs.

18. - [MED] [ARCH] 15 files use JdbcTemplate raw SQL directly, including controllers (BookingController, SalesController, AnalyticsController, ClientController, ShiftController, PublicStudioController, CommissionController, InvitationController). Persistence is mixed JPA-repository + ad-hoc SQL in the web layer, with no repository abstraction for the SQL paths — inconsistent and SQL-injection-prone if any string is concatenated.

19. - [MED] [QUALITY] src/main/java/com/booksy/{catalog,booking,timeoff,staff}/exception/GlobalExceptionHandler.java — Four separate `@RestControllerAdvice` classes, none scoped with `basePackages`, so all four apply globally to every controller with ambiguous ordering; the other six modules (auth, hours, notification, business, payment, invitation) contribute none. Error responses are inconsistent by module. Should be one platform-level handler.

20. - [MED] [QUALITY] (repo-wide) — DTO mapping is entirely manual; no MapStruct (absent from pom) and no ModelMapper. Given the entity↔DTO volume this is boilerplate and drift-prone; MapStruct (compile-time, Lombok-compatible) would remove it.

21. - [MED] [FEATURE] src/main/java/com/booksy/booking/controller/AnalyticsController.java:335-343 — "stub endpoints for less critical analytics tabs": `GET /business/{id}/performance` returns `{"staffDetails": [], "message": "..."}` — a hardcoded empty placeholder masquerading as a real endpoint. Client sees success with no data.

22. - [MED] [FEATURE] src/main/java/com/booksy/catalog/service/ServiceCatalogService.java:288 — "Combo items (stub — returns staff assignments reused as placeholder)": combo functionality returns unrelated staff-assignment data as a placeholder. Wrong data returned, not an error.

23. - [LOW] [FEATURE] src/main/java/com/booksy/{analysis,availability,client,onboarding,referral,sales} — six modules are empty `package-info.java`-only stubs (reserved namespaces). Dead scaffolding; `availability` in particular overlaps with booking's AvailabilityCalculationService, risking confusion about where availability lives.

24. - [LOW] [QUALITY] pom.xml:38, 63-67 — spring-boot-starter-webflux + Resilience4j (3 artifacts) are retained "only" for Stripe/SMTP and the not-yet-flattened availability pipeline. Once Phase C lands these are dead weight pulling in Reactor/Netty into an otherwise servlet-stack app. Track for removal.

### Security / config

25. - [HIGH] [SECURITY] src/main/resources/application.yml:70 — `jwt.secret` defaults to `local-dev-only-secret-change-in-prod!!` when `JWT_SECRET` is unset. Fail-open: a prod deploy that forgets the env var silently signs tokens with a public, source-committed key → full auth bypass. Should fail fast (no default) when the profile is prod.

26. - [MED] [SECURITY] src/main/resources/application.yml:16-18 — datasource username/password default to `postgres`/`postgres` when env unset (same fail-open pattern). Redis password (line 46) and SMTP/Stripe/Twilio/FCM creds default to empty; nothing validates required secrets at startup.

27. - [LOW] [SECURITY] src/main/resources/application.yml:76 — CORS `allowed-origins` hardcodes a bare VPS IP (`187.124.190.92`) and a specific Vercel URL over `http://` (not https) directly in committed config rather than env-driven per environment. Infra detail in source; changes require a rebuild.

28. - [LOW] [SECURITY] src/main/resources/application.yml:76-79 — `cors.allow-credentials: false` while the app is JWT-in-Authorization-header based; fine today, but note it precludes cookie-based auth and should be an explicit, documented decision.

### Observability

29. - [MED] [DEVOPS] src/main/resources/application.yml:124-131 — Actuator exposure is locked to `health` only. No `metrics`, no `prometheus`, no `info`. Combined with #30 there is no metrics scraping surface for a production service handling payments.

30. - [MED] [DEVOPS] pom.xml:73 — actuator is present but `micrometer-registry-prometheus` is not a dependency, so even if exposure were opened there is no Prometheus endpoint. No metrics backend wired at all.

31. - [LOW] [DEVOPS] SecurityConfig.java:45 — `/actuator/info` is permitAll in security but not in `management.endpoints.web.exposure.include` (health only), so it 404s. Security config and management config disagree.

32. - [HIGH] [DEVOPS] (repo-wide) — No request tracing / correlation IDs: no MDC, no `traceId`/`X-Request-Id` filter, no Micrometer Tracing / OTel dependency. `logging.level` is a single line (`com.booksy: INFO`); no structured/JSON logging, no per-module levels. In a multi-tenant monolith that absorbed 18 services, a request cannot be correlated across modules in logs — very hard to debug production incidents.

33. - [LOW] [QUALITY] (repo-wide) — No code formatting/linting: no Spotless, Checkstyle, PMD, SpotBugs, or `.editorconfig`. Style is unenforced; nothing gates the build on it (compounds #11 — no CI to run it anyway).

### Dependency hygiene

34. - [MED] [SECURITY] pom.xml:9-10 — Spring Boot 3.1.5 (released Oct 2023) is past end of OSS support; 3.2/3.3/3.4 exist with security fixes. Running an EOL Spring Boot line on a payments backend is a standing CVE-exposure risk. No dependency-scanning (Dependabot/OWASP) is configured.

35. - [LOW] [QUALITY] pom.xml:21 vs README:41 — pom sets `java.version` 17 but README warns "Requires JDK 17–21, NOT JDK 25" due to Lombok's annotation processor producing nothing on 25. This toolchain fragility is documented only in prose; no Maven `<release>`/toolchains enforcement or CI matrix pins it, so a JDK-25 build fails cryptically.

36. - [LOW] [DEVOPS] README.md:50-56 — README "Status" says Phases B and C are still outstanding and the app "still to do before this can run", i.e. the repo self-documents as not-yet-runnable. No accurate runbook/quickstart for the current (post-Phase-B) state; onboarding docs are stale relative to code.

## Themes
- **Half-finished monolith consolidation**: dead WebClient microservice clients (#1-3) and missing Flyway baseline (#4) make the app non-runnable as-is — the single biggest risk.
- **No safety net**: 1 test, no CI, no context/integration tests, unenforced boundaries (#5-9,11).
- **Financial correctness**: money in `double` + untested checkout (#10,16,17).
- **Ops blind spots**: no tracing, no metrics backend, no graceful shutdown/timeouts, no containers/profiles (#12-15,29-32).
