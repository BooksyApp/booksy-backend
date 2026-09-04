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
| Staff (create/edit/assign a service) | ✅ verified 2026-09-04 | Exercised via the salon-hub UI — 0 console errors, no backend errors in `docker logs`. |
| Services (create) | ✅ verified 2026-09-04 | Same — clean. (Price display bug is frontend-only, see salon-hub#12.) |
| Clients / Sales checkout / Analytics | ⬜ not yet tested | Next up. |

## Known issues filed (backend root cause)

| Issue | Severity | Summary | Status |
|---|---|---|---|
| [#449](https://github.com/BooksyApp/booksy-backend/issues/449) | high | `WebSocketConfig` allowed-origin list hardcoded/stale → every WS handshake 403'd in prod | Fixed, PR [#451](https://github.com/BooksyApp/booksy-backend/pull/451) merged, re-verified live |
| [#450](https://github.com/BooksyApp/booksy-backend/issues/450) | high | `BusinessHoursService.getByBusiness` wrote inside a `readOnly=true` tx → 500 for any business with no hours rows | Fixed, PR [#451](https://github.com/BooksyApp/booksy-backend/pull/451) merged |
| [#453](https://github.com/BooksyApp/booksy-backend/pull/453) (PR, no standalone issue — see salon-hub#6) | high | `BusinessUpdateRequest`/`PUT /api/businesses/{id}` was missing `city`/`country`/`latitude`/`longitude`, forcing salon-hub's registration wizard into a redundant duplicate-business `POST` | Fixed, merged, re-verified live 2026-09-04 (fresh account, DB-checked: 1 business row) |

## Test/leftover data on the VPS

- `owner_id=1` (`qa-test-2026090401@booksy-test.dev`): the original salon-hub#6 repro — two businesses (ids 1, 2). Safe to delete now that the fix is verified.
- `owner_id=2` (`qa-test-2026090402@booksy-test.dev`, business id 3): used for the #453/#6 re-verification and this session's Staff/Services checks — one staff member, one service. Fine to keep or delete.
