# Booking availability algorithm

One engine decides both what start times are offered and what bookings are accepted:
`com.booksy.booking.availability.SlotEngine` (pure Java, no Spring, no clock, no DB).
It is fed by `AvailabilityCalculationService.plan(...)` and used by:

| Caller | Path |
|---|---|
| Customer / web / business app slot list | `GET /api/public/studios/{b}/services/{s}/slots` → `calculateDailySlots` |
| Multi-service basket | `POST /api/public/studios/{b}/basket/slots` → `BasketPlanner` → `SlotEngine.chain` |
| Customer create / reschedule | `CustomerBookingService.requireOfferedSlot` → same `calculateDailySlots` + `explain` for the 409 reason |
| Salon (hub / mobile) create / update | `BookingController` → `BookingScheduleValidator` + buffer check, overridable by the salon |

## 1. Audit — behaviour before this change (2026-11-27)

| # | Defect | Effect |
|---|---|---|
| D1 | Step = the service's `booking_interval`, else its duration. No salon setting. | A 60-min service offered only 09:00, 10:00…; every service had its own grid. |
| D2 | Grid anchored at `max(salon opening, staff shift start)`. | Two staff → two different grids (09:00/09:15 vs 09:10/09:25) merged in one list. |
| D3 | Loop used `LocalTime.plusMinutes`, which wraps at midnight; closing `00:00` gave `start < end` false. | Salon open until midnight: no slots at all; a late close (e.g. 23:45) could wrap and loop forever. |
| D4 | Lead time / horizon read from `min_booking_notice_minutes`/`max_booking_days_ahead` (V81, default 30/180) for the slot list but from `min_lead_time_minutes`/`max_advance_days` (V50, default 0/365) in the write-time validator. | The list and the validator disagreed. |
| D5 | Customer create re-check (`requireOfferedSlot`) passed `extraMinutes = 0`. | Selected add-ons were ignored by the re-check; a slot whose add-ons overran closing or the next booking was accepted (only raw overlap stopped by the DB). |
| D6 | Partial time-off tested against `[start, start+duration)` only (no buffer). | The cleanup buffer could run into a break / time-off. |
| D7 | Buffer overlap was checked by a separate SELECT before insert; the GiST `no_overlap_booking` constraint only covers the raw `[start,end)`. | Two concurrent bookings colliding only through a buffer could both commit. |
| D8 | Basket: start times scanned from a hard-coded 06:00 on a 5-min grid; a chained step after a 37-min service (off the 5-grid) could never be placed; the same staff continuing ignored their own cleanup buffer. | Salons opening before 06:00 lost slots; durations not multiple of 5 broke chains; back-to-back with cleanup was wrong. |
| D9 | Customer 409 for a non-offered time had only a free-text reason. | Apps could not show a specific message. |
| D10 | Reschedule probe counted the booking being moved as busy. | Moving a booking by 15 min inside its own window was refused. |

Not defects (kept): padding is per side (an existing booking blocks its own `padding_before/after`), parallel clients, group classes (`is_class`), slot holds, staff-specific durations, the salon's override of conflicts.

Not modelled: chairs/rooms. `resource_types` (V67) exists but the slot engine never read it before and does not now (follow-up). Breaks are recurring time-off blocks (`TimeOffApi`); there is no separate break table.

## 2. Specification (implemented)

All arithmetic is in **integer minutes of the salon's local day** (0 = 00:00, 1440 = the midnight ending the day). All intervals are **half-open `[start, end)`**: `[10:00, 11:00)` and `[11:00, 11:30)` do not overlap. No floating point. The salon's day and "now" come from `businesses.timezone` (default `Asia/Baku`), never the server clock.

### Inputs per staff member and date
- **work** = salon hours for the date (`hoursForDate`, exceptions included) ∩ the staff member's windows: the `shifts` rows for that exact date when there are any (several = split shift, the gaps become **blocked**), else the weekly hours for the weekday (same rule as the rota). Closing `00:00` / `23:59:59` = 1440, but the last client minute is 23:59 (1439): an appointment ending at 24:00 cannot be stored on one date.
- **blocked** = time-off (approved or pending) / split-shift gaps / `recurring_blocks` valid on the date (the staff member's own and salon-wide ones; full day = `[0,1440)`).
- **busy** = every booking that holds time (`PENDING`, `CONFIRMED`, `COMPLETED`; `CANCELLED` and `NO_SHOW` release it — the `no_overlap_booking` constraint agrees since V409) and every other customer's live slot hold of that staff on that date, each widened by **its own** service's padding: `[start − padBefore, end + bufferAfter)`. `end` is the stored end time (base or staff duration + add-ons).

### A request
For service `S` with staff `T`: `serviceMinutes = (T's own duration or S.duration) + Σ selected add-on durations`; `processing = S.processing_during + S.processing_after` (client stays, staff free); `bufferAfter = S.padding_after` ("Təmizlik vaxtı"); `padBefore = S.padding_before`.

- occupies the staff for `O(s) = [s − padBefore, s + serviceMinutes + bufferAfter)`
- keeps the client for `C(s) = [s, s + serviceMinutes + processing)`

### Validity of a start `s` (`SlotEngine.check`, first failing rule is the reason)
1. `OFF_GRID` — `(s − anchor) mod step ≠ 0` (skipped for a chain's later steps).
2. `BELOW_LEAD_TIME` — `s < earliest`, where `earliest = ceil(now_salon + lead)` on that date (past times are always below).
3. `STAFF_NOT_WORKING` — no work window.
4. `OUTSIDE_HOURS` — `C(s) ⊄ work`. **The service end must be within hours; the cleanup buffer may run past closing** (and the before-padding before opening): cleanup after the last client is staff time, as in Fresha/Booksy. A salon that wants otherwise shortens its hours.
5. `TIME_OFF` — `O(s)` intersects a blocked span (the buffer may not run into a break or time-off).
6. `SLOT_TAKEN` — `O(s)` intersects a busy span (parallel-client services: allowed while every overlapped booking allows parallel and the count stays under the limit).

Equivalently: `O(s)` lies inside one free window of `work − blocked − busy`, with the window touching closing extended past it for the buffer only (`SlotEngine.freeWindows`).

Day-level reasons: `CLOSED_DAY` (salon closed), `BEYOND_MAX_ADVANCE` (after `today + horizon`).

### Back-to-back
Booking A `[10:00, 11:00)` with buffer 0 → next start 11:00. With buffer 5 → next start 11:05 (on a 5-min grid; on a 15-min grid the first mark ≥ 11:05, i.e. 11:15).

### Grid
- `businesses.slot_interval_minutes` ∈ {5, 10, 15, 20, 25, 30}, default 15 (V408, CHECK constraint, 400 on other values).
- **Anchored at the salon's opening time for that date** (not at :00, not at the staff shift start). Reason: 25 does not divide 60, so a :00 anchor gives 09:10/09:35 for a 09:00 opening; the opening anchor gives 09:00, 09:25, 09:50… and one grid for the whole salon. A staff member who starts at 09:10 gets the first salon mark ≥ 09:10.
- `services.booking_interval` > 0 (salon-hub "Booking interval", 1-720 min) replaces the salon step for that service, same opening anchor (founder decision 2026-11-29; 0 = salon step). A basket uses its first service's interval; a package its own `booking_interval` (default 15).

### Lead time and horizon
`lead = max(min_booking_notice_minutes, min_lead_time_minutes)`; `horizon = min(max_booking_days_ahead, max_advance_days)` — the stricter of the two legacy pairs (D4). VIP clients skip the notice only. The salon path (hub/mobile `POST /bookings`) keeps its own overridable validator.

### Any staff
The list is the union over eligible staff (assigned to the service and active; every active staff member when the service has no assignment). At create time exactly the staff whose own list contains that start are candidates (same calculator per staff), and the salon's `staff_assignment_mode` ranks them (`StaffAssignmentService.rank`); ties are deterministic in that ranker. The basket uses the same ranker, with the staff of the previous step first.

### Multi-service chain (`SlotEngine.chain`)
Ordered steps (the customer's order, never reordered), each with a pinned staff or "any". Step 1 starts at `s` (on the grid). A later step starts once the client has left every earlier step; a staff member already in the visit is ready only after their cleanup buffer plus the next step's before-padding. Preference order per step: back to back (gap 0 for every candidate, in ranker order with the previous staff first: fewest changes of master), then gap 5, then gap 10; only when none of those completes the chain, and only with `allow_parallel_services`, the step starts together with the previous one on another staff. Two steps never overlap for the client unless that parallel placement is allowed and the services differ and are not in the same category (`services.category_id`: two hair services are on the same head). Depth-first with full backtracking (node budget 20 000), so a start is listed whenever ANY assignment of staff fits. A combo step's "time between services" (`visit_package_steps.gap_after_minutes`, V416) is a required wait after the client's previous step (staff free meanwhile); the 0/5/10 tolerance comes on top and such a step is never placed in parallel. Packages add the same gap to the step offsets and total length. Every step must pass `check` (no grid) against existing bookings, and in-chain placements block each other with their buffers. The response carries the staff and times per step. The booking path (`/bookings/basket`, and `/bookings/cart` without add-ons) takes the staff-day locks of the plan's masters in id order, plans again under them and books only an identical plan, in one transaction; the apps pin "any" steps to the shown master with `staffAutoAssigned: true`, which the server releases back to "any" if that master was taken meanwhile.

### Create path and concurrency
1. `lockStaffDay(staff, date)` = `pg_advisory_xact_lock(staffId, epochDay)` inside the transaction (customer: `inTx` around lock → re-check → insert; salon: inside the `@Transactional` controller method, before conflict collection).
2. Re-check with the same engine and inputs (add-on minutes included).
3. Insert; the GiST `no_overlap_booking` constraint remains the final guard for raw overlap.

409 body (customer path): `ProblemDetail` with `code` ∈ `SLOT_TAKEN, OUTSIDE_HOURS, CLOSED_DAY, STAFF_NOT_WORKING, TIME_OFF, BELOW_LEAD_TIME, BEYOND_MAX_ADVANCE, OFF_GRID`. Salon path: unchanged `BOOKING_CONFLICTS` with `conflicts[].type`.

### API additions (backward compatible)
- `GET/PUT /api/businesses/{id}/settings`: `slotIntervalMinutes`.
- `GET …/slots`: `slotIntervalMinutes`, `nextAvailableDate` (next day with free times within 14 days when this one is empty).
- `GET …/slots` and `GET …/staff-availability`: `addonIds` (public ids, repeated or comma-separated); their minutes are summed server-side exactly as the booking does and added to `extraMinutes`. `staff-availability` also takes `extraMinutes`.
- Customer create / reschedule: a client-sent `endTime` is ignored; the stored end is derived (service or staff duration + add-ons; on reschedule the booking keeps its length). Reschedule 409s carry `code` (`SLOT_TAKEN`, …) and run under the staff-day lock.

### Known limits
- Processing time: the staff is considered free during processing; the cleanup buffer is counted from the service end, not after processing.
- A basket takes its masters' staff-day locks in id order before writing, so two baskets cannot deadlock each other.
- Resources (chairs/rooms) are not part of the engine yet.

## 3. Tests
- `SlotEngineTest` — grid 5/10/15/20/25/30, opening anchor, durations off the step, buffers both sides, add-ons, last start / closing, buffer past closing, processing, midnight, breaks/time-off edges, lead time, parallel, any staff, chains (different/same staff, any-staff resolution, parallel).
- `SlotEnginePropertyTest` — 1500 seeded random days vs an independent minute-mask oracle; every slot on grid, never overlapping, accepted by `check`, gone once booked, greedy day fill never overlaps.
- `AvailabilityExactnessTest` — wired service: salon step, Baku time zone, stricter lead/horizon, own buffers, add-ons, reasons, offered ⇒ accepted ⇒ disappears.
- `StaffDayLockConcurrencyTest` — Testcontainers Postgres: 8 racing buffer-conflicting writers, exactly one wins.
