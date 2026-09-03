# Booking / Hours / TimeOff / Availability / Staff — Business-Logic Review

Scope: `com.booksy.booking` (28 files), `hours`, `timeoff`, `availability` (stub), `staff`.
Severity: CRITICAL / HIGH / MEDIUM / LOW. Categories: BUG, PERF, SECURITY, QUALITY, FEATURE.

## Availability / slot engine

1. `[HIGH] [BUG]` AvailabilityCalculationService.java:191-193, 326-331 — The slot engine (`addStaffSlots`) and coarse calc (`isStaffAvailable`) only honor **full-day** time-off (`TimeOffResponse.conflictsWith`). Partial time-off (a staff member off 12:00–14:00) is **never** applied — `conflictsWithSlot` exists but is never called anywhere. Result: customers can book concrete slots that fall inside a partial time-off window. Concrete correctness bug in the core availability path.

2. `[HIGH] [BUG]` StaffService.java:182-195 / StaffClient.java:32 / BusinessHoursClient.java:28 / TimeOffClient.java:28 / ServiceCatalogClient.java:29 — In a modular monolith the availability clients call **remote microservice hostnames** (`http://staff-service`, `http://business-hours-service`, `http://time-off-service`, `http://service-catalog-service`, and StaffService.deactivate calls `http://booking-service:8084`). With the gateway/microservices gone these hosts don't resolve, so every circuit breaker trips to fallback: `getStaffDetailsFallback` returns a StaffResponse with **no working-hours maps** → `isWorkingOn()` is false for every day → the `/slots` and `/availability` endpoints silently return **empty** availability. This is the dominant real-world failure mode of the whole feature.

3. `[HIGH] [BUG]` AvailabilityCalculationService.java:369-373 — `calculateAvailableSlotsForStaff` calls `apt.getStatus().equals("CANCELLED")` with `.equals` on a possibly-null status (Appointment.status is a nullable String, and `getBookedAppointments` returns rows incl. those with null status). NPE → the whole date calc throws. Compare with `addStaffSlots` which correctly null-guards. Use `"CANCELLED".equals(apt.getStatus())`.

4. `[MEDIUM] [BUG]` AvailabilityCalculationService.java:364-375 — Coarse slot count is `totalMinutes / duration - COUNT(appointments)`. It subtracts a raw **count** of appointments regardless of their duration or actual time, ignores partial time-off, ignores padding, and ignores whether the booked slots even overlap the working window. `availableSlotsCount` returned to the customer app is therefore meaningless/wrong. Should compute real free intervals like the Phase-2 engine does.

5. `[MEDIUM] [PERF]` AvailabilityCalculationService.java:62-68, 264-268 — `calculateServiceAvailability` fans out one Mono per date (`daysAhead`+1 ≈ 31) and each re-fetches business hours, service duration, and appointments **per date**, plus per-staff time-off HTTP calls inside each. That's ~31× redundant business-hours/service-info/appointments lookups and N staff × 31 time-off calls. Classic N+1 across the date range; batch business-hours/service-info once and query appointments over the whole range in one shot.

6. `[MEDIUM] [PERF/BUG]` AvailabilityCalculationService.java:448-466 — `getBookedAppointments` runs a **blocking JPA call inside `Mono.fromCallable` with no `subscribeOn(boundedElastic)`**, and it's zipped into the reactive chain in `calculateServiceAvailability` (which, unlike `calculateDailySlots`, never `publishOn`s elastic). The blocking DB call executes on the Netty event-loop thread → thread starvation under load. Also the nested try/catch around a compile-time-resolved repository method is dead defensive code.

7. `[MEDIUM] [BUG]` AvailabilityCalculationService.java:448-455 — `getBookedAppointments` uses `findByBusinessIdAndAppointmentDate` (includes CANCELLED). The coarse path then NPEs on null status (see #3) and the slot path filters later — fine — but the intent method `findActiveByBusinessIdAndDate` exists and is unused. Using the non-active query needlessly loads cancelled rows.

8. `[MEDIUM] [FEATURE]` AvailabilityCalculationService.java (whole) vs ShiftController.java — Staff **shift overrides** (the `shifts` table, managed by ShiftController) are never consulted by the availability engine, which uses only recurring `staff_working_hours`. A one-off shift (extra day, different hours) has zero effect on bookable slots.

9. `[MEDIUM] [FEATURE]` StaffService.java:202-229 / AvailabilityCalculationService.java:194-200 — Working hours are a single `start..end` per day (one row/day). **Split shifts / lunch breaks cannot be represented**, so the engine offers slots straight through a midday break. `StaffWorkingHours` and `StaffResponse.workingHoursStart` are single-valued maps keyed by day.

10. `[LOW] [BUG]` AvailabilityCalculationService.java:63 — Date loop `for (date = startDate; !date.isAfter(endDate); …)` is inclusive of both ends → returns `daysAhead + 1` days (off-by-one vs the requested window).

11. `[LOW] [QUALITY]` AvailabilityCalculationService.java:490-500 — `getStaffDetailsSync` is `@Cacheable("staffDetails")` and **returns null on error**, which Spring will cache — a transient staff-service failure gets pinned in cache. It's also never evicted on staff update, so working-hours edits don't reflect in availability until TTL/restart.

12. `[LOW] [QUALITY]` AvailabilityCalculationService.java:138-139, 213-232 — Padding used in the slot engine is not applied by the booking-time conflict SQL (#16/#18 below): a slot the UI hides for buffer reasons can still be inserted directly, and two back-to-back bookings with zero gap are accepted even when the service requires padding. Availability model and persistence model disagree.

## Booking create / update (double-booking, state machine, validation)

13. `[CRITICAL] [SECURITY]` WebSocketConfig.java:52-54, 155-165 vs BookingController.java:534 — The STOMP subscription authorizer's `STAFF_TOPIC` regex is `^/topic/appointments/staff/(\d+)$`, but the server actually publishes to `/topic/appointments/{businessId}/staff/{staffId}` (see `publishAppointmentUpdate`). Neither `STAFF_TOPIC` nor `BIZ_TOPIC` (`^/topic/(?:…)/(\d+)$`) matches that 4-segment destination → `businessIdForDestination` returns null → "not a tenant-scoped topic — allow". **Any WS client can subscribe to `/topic/appointments/{anyBiz}/staff/{anyStaff}` with no ownership check and stream another tenant's live appointments** (client name/email/phone/price). Cross-tenant PII leak.

14. `[HIGH] [BUG]` BookingController.java:171-296 — `createBooking` never validates the requested slot against **business open days / opening hours / staff working hours / time-off**. It only checks past-date + staff overlap. An admin (or the public `/api/public/bookings` alias) can create appointments on a closed day, outside opening hours, or during staff time-off. The business rules enforced by the availability engine are not enforced at write time.

15. `[HIGH] [BUG]` BookingController.java:320-326, 345-364 — `updateBooking` does a **non-atomic** `SELECT COUNT(*)` conflict check then a separate `UPDATE` (TOCTOU race → double-book), unlike `createBooking` which is atomic. It also does **not** catch `DataIntegrityViolationException`, so if the V4 exclusion constraint fires on a racing update the client gets a 500 instead of 409.

16. `[MEDIUM] [BUG]` CustomerBookingController.java:99-161 — `createMyBooking` guards the auto-assign and double-booking checks behind `endTime != null`, but never derives or requires `endTime`. A body with no `endTime` skips both staff-assignment and conflict detection and tries to persist an appointment with a null `end_time` (NOT NULL column → 500, or an end-less booking). No `startTime < endTime` validation either.

17. `[MEDIUM] [BUG]` AnalyticsController.java:264-282 — `getClients` computes `returning_base` with `FILTER (WHERE … appointment_date < :start)` **inside** an outer query already constrained to `appointment_date BETWEEN :start AND :end`. The filter can never match (a row can't be both `< start` and `≥ start`), so `returning_base` is **always 0** → `returningClients` is always 0 and `newClients` always equals total. Retention/newClient metrics are structurally wrong.

18. `[MEDIUM] [BUG]` BookingController.java:199-207, 259-271 — Idempotency is not atomic: two concurrent requests with the same `idempotencyKey` both miss the initial `SELECT` and both insert; the loser hits the unique-key `DataIntegrityViolationException` and is mapped to a misleading 409 **"time slot already booked"** instead of returning the already-created booking. Idempotent retries can therefore surface as spurious conflicts.

19. `[MEDIUM] [QUALITY/BUG]` BookingController.java:374-389, 449-494 — No booking **state machine**: `confirmBooking` will confirm an already-CANCELLED or COMPLETED booking; `cancelBooking` will "cancel" a completed one; nothing prevents illegal transitions. There is also **no NO_SHOW endpoint** at all even though analytics reports `NO_SHOW` rates — no way to ever set that status. `deleteBooking` hard-deletes (loses history/audit).

20. `[MEDIUM] [BUG]` CustomerBookingController.java:250-292 — Reschedule takes new `startTime` from the body but keeps the old `endTime` if the body omits it, so moving the start without a new end silently changes/breaks the service duration. Service duration is never re-derived; the stored window can become inconsistent.

21. `[LOW] [BUG]` BookingController.java:183-186 — `createBooking` rejects only past **dates** (`appointmentDate().isBefore(LocalDate.now())`), not past **times today**. An appointment can be created for 2 hours ago on the current date. (CustomerBookingController does the stricter LocalDateTime check; admin path is inconsistent.)

22. `[LOW] [QUALITY]` BookingController.java:222, CustomerBookingController.java:108, TimeOff.java:71, SalesController.java:157 — Pervasive `LocalDateTime.now()` / `LocalDate.now()` with **no zone**, relying entirely on the container's `TZ=Europe/Warsaw`. Any deploy without that env var (or a multi-timezone tenant) silently shifts all past-time checks and audit timestamps. DST transition days can also mis-evaluate "past" near midnight. No `ZoneId` is ever pinned in the write path.

23. `[LOW] [BUG]` BookingController.java:208-231 — The `WHERE NOT EXISTS` conflict subquery keys on `staff_id`. For no-staff admin bookings (`staffId <= 0`) all such rows collide on `staff_id = 0`, so unrelated staff-less bookings falsely conflict; conversely the exclusion constraint may treat 0 as a real resource.

## Time-off

24. `[HIGH] [BUG/FEATURE]` TimeOff.java:40-47, TimeOffService.java:83-123, TimeOffResponse.java:21-43 — **Recurring time-off is stored but never expanded.** `isRecurring`/`recurrencePattern`/`recurrenceEndDate` are persisted, but the appointment-conflict check on create, the repository date queries, and `TimeOffResponse.conflictsWith` all only consider the literal `[startDate, endDate]`. A weekly recurring day off does not block availability or bookings outside its first occurrence.

25. `[MEDIUM] [BUG]` TimeOffService.java:52-73, 125-139 — `create` does not validate `startDate <= endDate` or `startTime < endTime`, and `update` re-runs **no** appointment-conflict check — you can move a time-off block on top of existing confirmed appointments. `update` is also null-guarded per-field so a partial-day block can't be cleared back to full-day cleanly.

26. `[LOW] [BUG]` TimeOffService.java:161 — `toResponseDto` casts `staffId` via `(int)(long) t.getStaffId()`, silently truncating a `Long` staff id to `int`. Consistent with the int-based ids elsewhere but a real overflow bug past 2^31.

## Hours

27. `[MEDIUM] [BUG]` BusinessHoursService.java:52-94 — `getForDate` returns a single `start/end` pair for the requested day but, when today's entry is missing/disabled/has null times, falls back to the **first enabled day's** hours (e.g. returns Saturday's 10–15 for a Monday query). Since `BusinessHoursResponse` carries only one start/end for the whole `openDays` set, per-day hours are lossy and the fallback can hand the booking engine the wrong day's hours.

28. `[LOW] [QUALITY]` BusinessHoursService.java:100-118 — `bulkUpsert` does no validation that `startTime < endTime` or that `dayOfWeek` is a valid day name; a bad payload persists inverted/garbage hours that later silently zero out availability (`effStart !isBefore effEnd`).

29. `[LOW] [QUALITY]` BusinessHoursService.java:139-142 — `initializeDefaults` sets weekend rows `enabled=false` but still writes start/end 10:00–15:00; combined with #27's fallback these "closed" times can leak into a fallback range.

## Payments

30. `[HIGH] [SECURITY]` PaymentController.java:26-46 — `createCheckout` looks a booking up **by id only** (no business/tenant scoping, no ownership check) and takes attacker-controlled `successUrl`/`cancelUrl` query params passed straight to Stripe. Any authenticated user can create a checkout session for **any** booking id (enumerable), and the success URL is an open redirect vector. `businessId` isn't in the path so the tenant filter can't scope it.

31. `[MEDIUM] [BUG]` PaymentController.java:44, 52-54 — Currency is hard-coded `"usd"` while the deployment is Europe/Warsaw (PLN); customers are charged in the wrong currency. `amount.multiply(100).longValue()` also truncates sub-cent fractions rather than rounding.

32. `[MEDIUM] [BUG]` PaymentConfirmationController.java:43-46, 129-149 — `confirmPayment` never validates `discountAmount <= subtotal` (SalesController does), so `total = subtotal - discount + tip` can go **negative**, and that negative sale plus a flip of the appointment to `PAID/COMPLETED` is committed. It also issues **DDL at runtime** (`CREATE TABLE … sales`) on the request path, racing Flyway and drifting from the managed schema.

33. `[MEDIUM] [BUG]` SalesController.java:164, 246-257 — Subtotal is computed with `toInt(quantity)` (no floor of 1), but each line item is **stored** with `Math.max(1, qty)`. A payload with `quantity:0` yields subtotal 0 (passing the subtotal-match check) while line items persist at qty 1 — stored totals disagree with the sale total. The auto-create-table retry INSERT (line 223) also omits the `appointment_id` column, losing the appointment link when the table is created on the fly.

34. `[LOW] [SECURITY]` PaymentController.java:48-78 — The webhook updates `appointments.payment_status='PAID'` by `bookingId` from Stripe metadata with **no tenant/business scoping** and no event-id dedup table (only the signature gates it). Signature verification is correctly fail-closed (PaymentService.java:77-94) — good — but a valid event for one tenant can only be trusted as far as the metadata.

## Staff

35. `[MEDIUM] [BUG]` StaffService.java:169-196 — `deactivate` cancels future appointments by POSTing to `http://booking-service:8084/...` (microservice relic in a monolith → host unresolvable). Deactivation soft-deletes the staff row but their **future appointments are never cancelled**, leaving orphaned bookings on a now-inactive staff member. Fire-and-forget swallows the failure.

36. `[MEDIUM] [SECURITY]` StaffController.java:44-57, StaffService.java:47-53 — `getAllActive(null)` returns **every business's** staff via `findAll()`. The controller blocks authenticated end-users without a `businessId`, but any path that reaches the service with `businessId == null` (internal call, or a request lacking the `X-User-Id` header the filter is supposed to inject) leaks all tenants' staff. Relies entirely on an upstream header being present.

37. `[LOW] [QUALITY]` StaffService.java:202-229 — `saveWorkingHours` silently `continue`s/skips invalid or unparseable schedule entries (logs a warn) and returns success. A client that sends a malformed schedule gets a 201 with hours quietly dropped — no feedback that the schedule wasn't saved.

38. `[LOW] [BUG]` ShiftController.java:61-97 — `createShift` performs no overlap check against the staff's existing shifts or their recurring working hours, and no `startTime < endTime` validation; overlapping/inverted shifts persist freely. (And since availability ignores shifts entirely — #8 — they have no effect anyway.)

## Cross-cutting / infra

39. `[MEDIUM] [QUALITY]` FlywayRepairConfig.java:16-21 — `flyway.repair()` runs on **every** startup before `migrate()`, which rewrites the schema-history checksums and clears failed entries automatically. This masks genuinely failed/edited migrations (a corrected-in-place script silently "passes"), defeating Flyway's integrity guarantees. Repair should be a deliberate ops action, not every boot.

40. `[LOW] [QUALITY]` AnalyticsController.java:82-121 — `getOverview` computes `current` revenue from the `sales` join but `prev` revenue from `appointments.price`, so `revenueChange`/`averageTicketChange` compare two different revenue bases (sales-with-tips-and-discounts vs raw price). Percentages are not comparable. `newClients` is also labelled "new" but counts all distinct clients in the period (no first-seen check).

41. `[LOW] [BUG]` BusinessHoursClient.java:33, StaffClient.java:36,48, TimeOffClient.java:33, ServiceCatalogClient.java:33,50 — Every client logs successful responses at **WARN** and errors via `System.out.println` (not the logger). Log-level inversion floods WARN with normal traffic and bypasses structured logging for the errors that matter.

## Summary
41 findings. Highest impact: (#13) cross-tenant appointment/PII leak over the WebSocket staff topic due to a subscription-authorizer regex that doesn't match the real published destination; (#2) the availability engine's HTTP clients point at dead microservice hostnames so `/slots` returns empty in the monolith; (#1) partial time-off is completely ignored by the slot engine; (#14) booking create enforces none of the business-hours/time-off rules the availability engine computes; (#30) unscoped Stripe checkout by booking id with an open-redirect success URL.
