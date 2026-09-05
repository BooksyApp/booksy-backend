# Live QA log — backend

Findings from exercising the deployed manager site (`https://srv1946733.hstgr.cloud`,
salon-hub frontend + this backend) with a real browser, cross-checked against
`docker logs booksy-app-1` on the VPS. Kept so a later session can read this instead of
re-running a full live pass. Update this file (not just the GitHub issue) whenever a
finding here gets fixed or a new one surfaces — one line per finding, most-recent flow
first.

See also: [`salon-hub/docs/QA-LOG.md`](https://github.com/BooksyApp/salon-hub/blob/main/docs/QA-LOG.md)
for frontend-only findings from the same passes — including salon-hub-only issues
(#9 sidebar/profile, #12 hardcoded currency) not repeated here since their root cause
is entirely on that side.

## Status by flow

| Flow | Status | Notes |
|---|---|---|
| Registration (`/register`, 6-step wizard) | ✅ verified 2026-09-04 | Backend-side confirmed correct: `POST /api/auth/register/business` → 201, `PUT /api/businesses/{id}` → 200 (single business row, DB-checked). |
| Login (`/login`) | ✅ verified 2026-09-04 | `POST /api/auth/login` → 200, `/api/auth/validate` → 200, 0 console errors. |
| Logout | ✅ verified 2026-09-04 | `POST /api/auth/logout` → 204. |
| Calendar data load (`GET /api/bookings/business/{id}`) | ✅ verified 2026-09-04 | 200 with a live business, `WebSocket: 🟢 Connected` confirmed in the browser. |
| Business Hours (`GET /api/business-hours/business/{id}`) | ✅ fixed (#450) | Was 500 for a business with no hours rows; fixed in PR #451. |
| WebSocket realtime (`/ws`) | ✅ fixed (#449), re-verified live | Was 403 in a permanent reconnect loop; fixed in PR #451. Live page now shows a connected badge. |
| Staff (create/edit/assign a service, `/api/staff/**`) | ✅ fixed + verified 2026-09-04 | See #454 — `update()` is now partial-update safe. |
| Services (create) | ✅ verified 2026-09-04 | Same — clean. (Price display bug is frontend-only, see salon-hub#12.) |
| **Domain: `BookingScheduleValidator` enforces `StaffWorkingHours`** | ✅ verified 2026-09-04 | Direct API test: a staff member with hours 09:00–17:00 correctly rejects an 18:00 booking (`422 "...after the staff member finishes work (17:00)"`) even on a day the *business* itself is still open until 19:00 — staff hours are checked independently of business hours, as designed. An 11:00 booking on the same day → `201`. |
| **Domain: `CommissionApi.recordSaleCommissions` math** | ✅ verified 2026-09-04 | A 10% rule + an $80.00 confirmed sale → `commissions` row with `commission_amount = 8.00`. Correct. (The gap is that nothing in salon-hub's UI ever displays this — see salon-hub#15, a frontend-only issue; the backend's read endpoints for it are correct and unused.) |
| `commission_payments` (V54, #455/#456) | ✅ fixed + live-verified 2026-09-05 | Full loop: sale → PENDING commission → Create Payment → `commission_payments` row + `commissions.status`→`PAID`, and (once salon-hub#20 landed) the UI panel reflects it immediately. See salon-hub QA-LOG for the frontend half. |
| **Domain: `BusinessHoursService` → booking rejection** | ✅ verified 2026-09-05 | Changed a business's Monday close time 19:00→15:00 via the API, confirmed persisted, then a 16:00 Monday booking attempt correctly `422`'d: `"Requested time is after the business closes (15:00)"`. Reverted and re-confirmed. |
| **Analytics (`AnalyticsService`, all `/api/analytics/**`)** | ✅ fixed + live-verified 2026-09-05 (see #458) | Was blind to walk-in Quick Sale revenue (all views queried `appointments` only). Fixed via #459/#460 + V55 backfill; live-verified on production: Overview now correctly shows `totalRevenue: 160.00`, `totalBookings: 2` for the same 2 sales that used to show $0. |
| Clients / Sales checkout (beyond payment-confirmation) | ✅ verified 2026-09-05 | Backend-side confirmed correct (see salon-hub QA-LOG for the frontend UX notes, #22/#23). |

## Known issues filed (backend root cause)

| Issue | Severity | Summary | Status |
|---|---|---|---|
| [#449](https://github.com/BooksyApp/booksy-backend/issues/449) | high | `WebSocketConfig` allowed-origin list hardcoded/stale → every WS handshake 403'd in prod | Fixed, PR [#451](https://github.com/BooksyApp/booksy-backend/pull/451) merged, re-verified live |
| [#450](https://github.com/BooksyApp/booksy-backend/issues/450) | high | `BusinessHoursService.getByBusiness` wrote inside a `readOnly=true` tx → 500 for any business with no hours rows | Fixed, PR [#451](https://github.com/BooksyApp/booksy-backend/pull/451) merged |
| [#453](https://github.com/BooksyApp/booksy-backend/pull/453) (PR, no standalone issue — see salon-hub#6) | high | `BusinessUpdateRequest`/`PUT /api/businesses/{id}` was missing `city`/`country`/`latitude`/`longitude`, forcing salon-hub's registration wizard into a redundant duplicate-business `POST` | Fixed, merged, re-verified live 2026-09-04 (fresh account, DB-checked: 1 business row) |
| [#454](https://github.com/BooksyApp/booksy-backend/pull/454) (PR, no standalone issue — see salon-hub#13) | high (defense in depth) | `StaffService.update()` unconditionally overwrote email/phone/position and unconditionally deleted-then-conditionally-replaced working hours — a caller updating one field silently wiped the rest. Paired with a salon-hub fix for the actual trigger. | Fixed, merged, re-verified live 2026-09-04 (saved working hours only → contact fields untouched; DB-checked) |
| [#455](https://github.com/BooksyApp/booksy-backend/pull/455) (PR, no standalone issue — see salon-hub#17) | high (missing feature) | `commissions.payment_id` referenced a payments table since V1 that never existed — recording a commission payout to a staff member had no backend at all, though the manager UI already had a "Create Payment" dialog built against the exact contract. | Fixed — new `commission_payments` table (V54) + `CommissionPaymentService`/`Controller`. Boot-verified against a scratch Postgres 16 (Flyway + Hibernate validate both passed). Live-verified end to end 2026-09-05. |
| [#456](https://github.com/BooksyApp/booksy-backend/pull/456) (PR, no standalone issue — see salon-hub#17) | high (silent, zero console errors) | Every raw-`JdbcTemplate`/`Map` commission/commission-rule/commission-payment `SELECT` shipped snake_case JSON (`sale_amount`, `commission_amount`) while every frontend TS interface reads camelCase — `undefined.toFixed()` crashed the Commissions tab a second time after the first fix, with no error to point at it. | Fixed — SQL column-aliased every relevant `SELECT` to camelCase. A first draft's `category_id` alias was caught and dropped by boot-verifying against real Postgres (that column was intentionally dropped by `V19__commission_rules_drop_category_id.sql` years ago; a mocked-JdbcTemplate unit test would never have caught it). Live-verified 2026-09-04/05. |
| [#458](https://github.com/BooksyApp/booksy-backend/issues/458) | **high** (materially wrong revenue reporting) | `AnalyticsService` computes Overview/Revenue/Bookings/Clients/Services/Staff/Performance/Cancellations/Peak-Hours/Retention/Profitability entirely from `appointments` — walk-in Quick Sales (`appointment_id IS NULL`, a first-class Sales-page flow) are invisible to all of them. Only `getPaymentMethods` is correct (reads `sales` directly). | Fixed — PR [#459](https://github.com/BooksyApp/booksy-backend/pull/459) (+ hotfix [#460](https://github.com/BooksyApp/booksy-backend/pull/460), see incident note below) — `SalesService.create()` now links every walk-in to a lightweight COMPLETED/PAID `appointments` row via `WalkInAppointmentLinker`; `V55` backfills existing appointment-less sales the same way. Boot-verified against real Postgres 16 (analytics revenue query correctly went from $50→$130 after backfill). |

### ⚠️ Incident: #459 merged with a real transaction-isolation bug (2026-09-05)

PR #459's first commit ran the new appointments-linking INSERT inside the *same* `@Transactional` as the sale's own INSERT. A JDBC exception there (e.g. a stale `business_id`, or the `no_overlap_booking` exclusion firing) was caught in Java — but that does nothing to undo Postgres marking the physical connection's transaction "aborted" (SQL state 25P02); the very next statement on it (the real `sales` INSERT) then failed too. CI's `SalesControllerTest` (Testcontainers, real Postgres) caught this correctly on the first push — but **the PR was merged into `main` before the fix commit landed**, because branch protection is off and nothing blocks merging a PR with a failing check. `main`'s own `Deploy` workflow for that merge then correctly failed too and did **not** ship — confirmed via `docker ps` on the VPS, still on the prior good image (`b8701fd`) throughout. Production was never at risk.

Fix: moved the appointments-linking insert into its own `WalkInAppointmentLinker` bean with `@Transactional(propagation = REQUIRES_NEW)` — a failure there now rolls back only its own separate physical transaction, never touching the caller's. Cherry-picked directly onto `main` as hotfix PR #460 (merged by the user) since #459 was already closed. `main`'s `Deploy` for #460 succeeded and the VPS now runs it (confirmed via `docker ps`). **Lesson for future sessions**: a red CI check on this repo does not block a merge — after opening a PR, actively watch its CI to completion (or ask the user to) before assuming it's safe, rather than treating "PR opened" as "done."

**Post-deploy live re-verification (2026-09-05, on the actual production VPS, business id 3)**: `GET /api/analytics/business/3/overview` now correctly returns `totalRevenue: 160.00`, `totalBookings: 2`, real `topServices`/`topStaff` — the V55 backfill migration ran automatically on deploy and retroactively linked the 2 real walk-in sales that had been sitting with `appointment_id IS NULL` since earlier in this QA pass. The Overview tab and the Payments sub-tab (salon-hub#21's fix) both render this correctly in the live UI: "Most Popular Method: CASH", "Highest Value Method: CASH", full breakdown table (2 transactions, 160.00 zł, 100.0%). Both #458 and #21 are fully closed, deployed, and live-verified end to end.

## Test/leftover data on the VPS

- `owner_id=1` (`qa-test-2026090401@booksy-test.dev`): the original salon-hub#6 repro — two businesses (ids 1, 2). Safe to delete now that the fix is verified.
- `owner_id=2` (`qa-test-2026090402@booksy-test.dev`, business id 3, plus ids 4 "test", 5 "Mika" from earlier Add-Business testing, and 6 "QA Add-Business Verify 04-09" from 2026-09-05's live re-verification): used for #453/#454/#6/#13's re-verification and the domain checks above. Business 3 has real, correctly-behaving test data as of 2026-09-05: 1 staff member (full contact info, Mon–Fri 09:00–17:00 hours, role MANAGER), 1 service, 1 commission rule (10%), 2 confirmed bookings, 2 completed walk-in sales ($80 each — intentionally left with `appointment_id IS NULL` as the #458 repro), 2 commission rows (both PAID via 2 `commission_payments`). Fine to keep or delete.
