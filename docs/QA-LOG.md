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
| Registration (`/register`, 6-step wizard) | ⚠️ works, but see #6 (salon-hub) | Backend side is fine; the account+business get created, JWT issued. Duplicate-business bug is frontend-caused. |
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

## Open backend-side gap (found scoping salon-hub#6, not yet filed as its own issue)

`BusinessUpdateRequest` (`PUT /api/businesses/{id}`) only accepts
`name, category, address, phone, website, description, depositPercent,
cancellationWindowHours, lateCancellationFee` — no `latitude`, `longitude`, `city`,
`country`, `buildingNumber`, `apartmentNumber`. The registration wizard's Step 3
(Location) collects exactly those fields. Fixing salon-hub#6 (stop double-creating a
business on signup, use the auto-created one + PUT to fill in details) needs this DTO
extended first, or location data collected during signup silently stops being saved.
File as its own backend issue when someone picks up salon-hub#6.

## Test/leftover data on the VPS

`owner_id=1` (a QA test account, `qa-test-2026090401@booksy-test.dev`) owns two
businesses, both named "QA Test Salon 04-09" (ids 1 and 2) — this **is** the live
reproduction of salon-hub#6, left in place on purpose as evidence. Safe to delete once
that issue is fixed and verified; not touched otherwise.
