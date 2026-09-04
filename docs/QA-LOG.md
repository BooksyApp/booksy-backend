# Live QA log — backend

Findings from exercising the deployed manager site (`https://srv1946733.hstgr.cloud`,
salon-hub frontend + this backend) with a real browser, cross-checked against
`docker logs booksy-app-1` on the VPS. Kept so a later session can read this instead of
re-running a full live pass. Update this file (not just the GitHub issue) whenever a
finding here gets fixed or a new one surfaces — one line per finding, most-recent flow
first.

See also: [`salon-hub/docs/QA-LOG.md`](https://github.com/BooksyApp/salon-hub/blob/main/docs/QA-LOG.md)
for frontend-only findings from the same passes.

## Status by flow

| Flow | Status | Notes |
|---|---|---|
| Registration (`/register`, 6-step wizard) | ⚠️ fix pending, see salon-hub#6 | Backend side is fine; the account+business get created, JWT issued. Fix for the duplicate-business bug is up as PR #453 (backend) + salon-hub PR #8 (frontend), not yet merged. |
| Login (`/login`) | ✅ verified 2026-09-04 | `POST /api/auth/login` → 200, `/api/auth/validate` → 200, 0 console errors. |
| Logout | ✅ verified 2026-09-04 | `POST /api/auth/logout` → 204. |
| Calendar data load (`GET /api/bookings/business/{id}`) | ✅ fixed (#450, #449) | Was 500/dead-realtime before PR #451 (merged, deployed). Not re-verified against live appointment data after the fix — only against an empty calendar. |
| Business Hours (`GET /api/business-hours/business/{id}`) | ✅ fixed (#450) | Was 500 for a business with no hours rows. Verified via server log + code fix; not re-clicked live after deploy. |
| WebSocket realtime (`/ws`) | ✅ fixed (#449) | Was 403 in a permanent reconnect loop. Not re-verified live after deploy (needs a browser Network-tab check on `/calendar`). |
| Staff / Services / Clients / Sales checkout / Analytics | ⬜ not yet tested | Next up. |

## Known issues filed (backend root cause)

| Issue | Severity | Summary | Status |
|---|---|---|---|
| [#449](https://github.com/BooksyApp/booksy-backend/issues/449) | high | `WebSocketConfig` allowed-origin list hardcoded/stale → every WS handshake 403'd in prod | Fixed, PR [#451](https://github.com/BooksyApp/booksy-backend/pull/451) merged 2026-09-04 |
| [#450](https://github.com/BooksyApp/booksy-backend/issues/450) | high | `BusinessHoursService.getByBusiness` wrote inside a `readOnly=true` tx → 500 for any business with no hours rows | Fixed, PR [#451](https://github.com/BooksyApp/booksy-backend/pull/451) merged 2026-09-04 |

## salon-hub#6 (duplicate business per signup) — fix in review

`BusinessUpdateRequest` (`PUT /api/businesses/{id}`) was missing `latitude`,
`longitude`, `city`, `country` — only `POST /api/businesses` accepted them. That gap
was what forced salon-hub's registration wizard into a redundant second `POST` instead
of `PUT`-ing the business `/api/auth/register/business` already provisions. Fixed in
PR [#453](https://github.com/BooksyApp/booksy-backend/pull/453) (extends
`BusinessUpdateRequest` + `BusinessService.updateBusiness`, 4 new
`BusinessServiceTest` cases, 282 tests green) — pairs with salon-hub PR
[#8](https://github.com/BooksyApp/salon-hub/pull/8), which stops the double-create.
Neither merged yet.

## Test/leftover data on the VPS

`owner_id=1` (a QA test account, `qa-test-2026090401@booksy-test.dev`) owns two
businesses, both named "QA Test Salon 04-09" (ids 1 and 2) — this **is** the live
reproduction of salon-hub#6, left in place on purpose as evidence. Safe to delete once
#453/salon-hub#8 are merged and re-verified live; not touched otherwise.
