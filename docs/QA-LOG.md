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
| Clients / Sales checkout (beyond payment-confirmation) / Analytics | ⬜ not yet tested | Next up. |

## Known issues filed (backend root cause)

| Issue | Severity | Summary | Status |
|---|---|---|---|
| [#449](https://github.com/BooksyApp/booksy-backend/issues/449) | high | `WebSocketConfig` allowed-origin list hardcoded/stale → every WS handshake 403'd in prod | Fixed, PR [#451](https://github.com/BooksyApp/booksy-backend/pull/451) merged, re-verified live |
| [#450](https://github.com/BooksyApp/booksy-backend/issues/450) | high | `BusinessHoursService.getByBusiness` wrote inside a `readOnly=true` tx → 500 for any business with no hours rows | Fixed, PR [#451](https://github.com/BooksyApp/booksy-backend/pull/451) merged |
| [#453](https://github.com/BooksyApp/booksy-backend/pull/453) (PR, no standalone issue — see salon-hub#6) | high | `BusinessUpdateRequest`/`PUT /api/businesses/{id}` was missing `city`/`country`/`latitude`/`longitude`, forcing salon-hub's registration wizard into a redundant duplicate-business `POST` | Fixed, merged, re-verified live 2026-09-04 (fresh account, DB-checked: 1 business row) |
| [#454](https://github.com/BooksyApp/booksy-backend/pull/454) (PR, no standalone issue — see salon-hub#13) | high (defense in depth) | `StaffService.update()` unconditionally overwrote email/phone/position and unconditionally deleted-then-conditionally-replaced working hours — a caller updating one field silently wiped the rest. Paired with a salon-hub fix for the actual trigger. | Fixed, merged, re-verified live 2026-09-04 (saved working hours only → contact fields untouched; DB-checked) |
| [#455](https://github.com/BooksyApp/booksy-backend/pull/455) (PR, no standalone issue — see salon-hub#17) | high (missing feature) | `commissions.payment_id` referenced a payments table since V1 that never existed — recording a commission payout to a staff member had no backend at all, though the manager UI already had a "Create Payment" dialog built against the exact contract. | Fixed — new `commission_payments` table (V54) + `CommissionPaymentService`/`Controller`. Boot-verified against a scratch Postgres 16 (Flyway + Hibernate validate both passed). |

## Test/leftover data on the VPS

- `owner_id=1` (`qa-test-2026090401@booksy-test.dev`): the original salon-hub#6 repro — two businesses (ids 1, 2). Safe to delete now that the fix is verified.
- `owner_id=2` (`qa-test-2026090402@booksy-test.dev`, business id 3): used for #453/#454/#6/#13's re-verification and the domain checks above. Has real, correctly-behaving test data: 1 staff member (full contact info, Mon–Fri 09:00–17:00 hours, role MANAGER), 1 service, 1 commission rule (10%), 1 confirmed booking, 1 completed sale, 1 commission row ($8.00). Fine to keep or delete.
