# Booksy Backend Code Audit

**Date:** 2026-09-03

This directory contains a consolidated code review of the Booksy backend (Spring Boot 3.1.5 modular monolith). The audit covers security and authentication, persistence and data access, the REST API surface, booking and scheduling logic, catalog/notification/payment flows, and architecture/testing/devops concerns. It consolidates findings from a per-area review into a single deduplicated set with severity and category classifications, plus concrete pointers to the affected code.

## Totals

**206 deduplicated findings** (from 236 raw).

**By severity:** Critical 7 / High 44 / Medium 89 / Low 66

**By category:** Security 54, Bug 55, Quality 46, Feature 19, DevOps/Arch 15, Perf 13, Testing 4

**By area:** Security & Auth 40, Persistence & Data 29, REST/API 30, Booking & Scheduling 37, Catalog · Notification · Payment 39, Architecture · Testing · DevOps 31

## Contents

- **[booksy-backend-audit.html](./booksy-backend-audit.html)** — the full formatted report. Open in a browser.
- Per-area raw source finding lists (Markdown):
  - [00-codebase-map.md](./00-codebase-map.md) — codebase map / orientation
  - [10-security-auth.md](./10-security-auth.md) — Security & Auth
  - [11-persistence-data.md](./11-persistence-data.md) — Persistence & Data
  - [12-rest-api.md](./12-rest-api.md) — REST / API
  - [13-booking-scheduling.md](./13-booking-scheduling.md) — Booking & Scheduling
  - [14-catalog-notification-payment.md](./14-catalog-notification-payment.md) — Catalog · Notification · Payment
  - [15-architecture-testing-devops.md](./15-architecture-testing-devops.md) — Architecture · Testing · DevOps

## Top must-fix

- **Unauthenticated `/api/public/bookings` exposure** — booking endpoints reachable without authentication.
- **JWT default committed secret + ADMIN bypass** — a default signing secret is committed to the repo and an ADMIN role check can be bypassed.
- **WebSocket cross-tenant appointment-PII leak** — appointment PII leaks across tenants over the WebSocket channel.
- **Cross-tenant IDOR on bare `/{id}` routes** — resources addressable by bare id with no tenant/ownership scoping.
- **Money-in-double + no payment idempotency + webhook returns 200 on failure** — monetary amounts stored as `double`, no idempotency on payment processing, and the payment webhook returns HTTP 200 even when handling fails.
- **Flyway `db/migration` empty so app fails `ddl-auto=validate` on fresh DB** — no migrations present, so a fresh database fails schema validation on startup.
- **Dead microservice URLs breaking availability/notifications** — hardcoded/dead service URLs break availability and notification features.
- **Near-zero test coverage** — 1 test for 115 classes.
- **No ArchUnit boundary enforcement** — module boundary rules are not enforced despite the ArchUnit dependency being present.
