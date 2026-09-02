# booksy-backend

The salon-hub backend as a single modular monolith. Replaces 18 separate Spring Boot
services plus an API gateway and a Eureka server.

## Why

The services were already a *distributed* monolith with none of the benefits: all of them
shared one Postgres database, deployed together from one compose file onto one VPS. The
split was actively costing us:

- Three services each ran `CREATE TABLE IF NOT EXISTS services`, two created `staff`, two
  created `categories` — with divergent column types. Two whole migrations
  (`V3__reconcile_staff_columns.sql`, `V4__reconcile_shared_columns.sql`) existed only to
  paper over the resulting deploy-order race. One ordered migration history makes that
  entire bug class impossible.
- `TenantAuthorizationFilter` and `CachedBodyHttpServletRequest` were byte-identical
  copies in nine services — ~1,800 LOC of pure duplication, now one copy each in
  `com.booksy.platform.security`.
- 17 of 18 poms inherited a parent that is published nowhere, so they could not build
  standalone at all.

## Layout

```
com.booksy
├── BooksyApplication      single entry point
├── platform/              shared kernel — everything may depend on this
│   └── security/          TenantAuthorizationFilter, CachedBodyHttpServletRequest
├── auth booking catalog staff hours timeoff business notification payment invitation
│                          the ten real modules
└── analysis availability client referral sales onboarding
                           reserved, empty (package-info.java only)
```

Module boundaries are enforced by an ArchUnit test rather than by Maven modules: no module
may reach into another except through its `api` package; everything may use `platform`.

## Build

Requires JDK 17–21. **Not JDK 25** — Lombok's annotation processor silently produces
nothing there, and the build fails with hundreds of "cannot find symbol" errors on
generated getters.

```bash
JAVA_HOME=$(/usr/libexec/java_home -v 21) mvn clean compile
```

## Status

Phase A complete: skeleton, all ten module source trees merged, duplicate filters
deduplicated, the 16 `application.yml` files merged into one. Compiles clean.

Still to do before this can run: the gateway's JWT/rate-limit/CORS filters ported to
servlet filters (Phase B), the Flyway baseline generated from the production schema, and
booking's six WebClient clients converted to direct bean calls (Phase C).
