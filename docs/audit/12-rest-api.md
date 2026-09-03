# 12 — REST / API Review (Booksy backend)

Scope: all `@RestController` across modules, request/response DTOs, validation, `platform.web`, and `business` controllers. Read actual source.

Severity: CRITICAL / HIGH / MEDIUM / LOW. Category: BUG / SECURITY / QUALITY / FEATURE / PERF.

---

## SECURITY

1. `[CRITICAL] [SECURITY]` BookingController.java:39 — `@RequestMapping({"/api/bookings", "/api/public/bookings"})` exposes the **entire** admin BookingController under the `/api/public/` prefix. `PublicRoutes.isPublic` treats anything starting with `/api/public/` as unauthenticated, and `TenantAuthorizationFilter` only maps the `/api/bookings` prefix (not `/api/public/bookings`) and passes through any request with no identity header. Net effect: `GET /api/public/bookings/business/{id}` returns every appointment (client name/email/phone PII) for any business, and `POST/PUT/DELETE /api/public/bookings/**` allow anonymous create/update/confirm/cancel/delete of any booking with no auth and no tenant ownership check. Full cross-tenant data exposure + mutation.

2. `[HIGH] [SECURITY]` catalog/exception/GlobalExceptionHandler.java:20 and timeoff/exception/GlobalExceptionHandler.java:18 — generic `@ExceptionHandler(Exception.class)` returns `ex.getMessage()` directly in the 500 ProblemDetail body, leaking internal details (SQL fragments, constraint names, NPE traces) to clients. Contrast with booking/staff handlers that return a generic message.

3. `[HIGH] [SECURITY]` ClientController.java:113, PaymentConfirmationController.java:79, SalesController (via generic handler) — 500 responses interpolate `e.getMessage()` ("Failed to create client: " + e.getMessage(), "Failed to create sale: " + e.getMessage()), leaking raw DB/exception text to the API caller.

4. `[HIGH] [SECURITY]` PaymentController.java:29-30 — `createCheckout` accepts `successUrl` / `cancelUrl` as free-form request params (default `http://localhost:5173/...`) and hands them to Stripe checkout. An attacker can supply arbitrary redirect targets → open-redirect / phishing off a trusted Stripe session. URLs should be server-controlled or allow-listed.

5. `[HIGH] [SECURITY]` SalesController.java:390 (createSalesTableIfNeeded), PaymentConfirmationController.java:129 (createSalesTable), CommissionController.java:31 (`@PostConstruct ensureSchema`) — controllers execute DDL (`CREATE TABLE/INDEX`) at runtime, triggered by request flow. Bypasses Flyway, causes schema drift, and runs arbitrary DDL on the shared DB from the request path. Schema must be migration-managed.

6. `[MEDIUM] [SECURITY]` AuthController.java:173 (`updateMe`) and 189 (`logout`) and 82 (`loginAlias`) — raw `Map<String,Object>`/`Map<String,String>` bodies with no `@Valid` and no DTO; mass-assignment-style parsing. `getMe`/`updateMe` return `Map<String,Object>` straight from the service (potential over-exposure of profile columns).

7. `[MEDIUM] [SECURITY]` InvitationController.java:24,44,74,97 and CommissionController.java:79,88,96 and ClientController.java:61 — endpoints return `SELECT *` rows directly to the client (`queryForList("SELECT * ...")`). Every DB column (including internal/audit fields and invitation PII: client_email, client_name) is exposed and the contract silently changes whenever a column is added.

8. `[LOW] [SECURITY]` application.yml:76 / CorsConfig.java:51 — `cors.allowed-origins` includes a plaintext `http://` VPS IP and uses `setAllowedOriginPatterns`. Combined with `allowed-methods` listing `PATCH` (no PATCH endpoints exist) the CORS surface is broader than the actual API. Low risk since `allow-credentials: false`.

---

## BUG

9. `[HIGH] [BUG]` Four separate `@RestControllerAdvice` classes each declare `@ExceptionHandler(Exception.class)` and `@ExceptionHandler(ResponseStatusException.class)` with **no** `basePackages`/selector: booking/exception/GlobalExceptionHandler.java:12, catalog:9, staff:12, timeoff:8. All are global; Spring picks one non-deterministically by advice bean ordering, so the *same* exception can produce a `ProblemDetail` (booking/catalog/timeoff) or a hand-built `Map` (staff), and may or may not leak `ex.getMessage()`. The API error contract is effectively random. Consolidate into one advice.

10. `[HIGH] [BUG]` CustomerBookingController.java:87-101,251-262 — request body is a raw `Map<String,Object>`; `Integer.parseInt(...)`, `LocalDate.parse(...)`, `LocalTime.parse(...)` throw `NumberFormatException`/`DateTimeParseException` on malformed input, surfacing as 500 instead of 400. No `@Valid`, no DTO, no field validation.

11. `[HIGH] [BUG]` BusinessController.java:29,44-46,111-112 — `Long.parseLong`/`Double.parseDouble` on raw `Map` values (ownerId, latitude, longitude) throw → 500 on bad input. No validation, no DTO.

12. `[MEDIUM] [BUG]` PublicAvailabilityController.java:67 — `LocalDate.parse(date)` on the raw `@RequestParam String date` throws `DateTimeParseException` → 500 (not 400). `daysAhead` (line 40) is also unbounded (caller can request arbitrarily large ranges). Prefer `@DateTimeFormat`/`LocalDate` param + bounds.

13. `[MEDIUM] [BUG]` BusinessHoursController.java:40 — `LocalDate.parse(date)` on a raw path `String` → 500 on malformed date. Other endpoints in the same app use `@DateTimeFormat(iso=DATE) LocalDate`; inconsistent and unsafe.

14. `[MEDIUM] [BUG]` ShiftController.java:69,73 — `Long.parseLong(body.get("staffId"))` and `LocalDate.parse(dateVal)` on raw map → 500 on bad input rather than 400.

15. `[MEDIUM] [BUG]` ServiceCatalogController.java:145 and 202-210 — `Long.parseLong(body.get("businessId"))` and addon creation from raw `Map` with no validation → 500 on malformed values; `createAddon`/`updateAddon` pass the whole `Map` into the service (mass assignment).

16. `[MEDIUM] [BUG]` AuthController.java:92-97 — `loginAlias` catches `ResponseStatusException` and returns `ResponseEntity.status(...).build()` with an **empty body**, discarding the reason; then catches generic `Exception` and coerces to 401, which can mask a genuine 500 (e.g. DB down) as "bad credentials".

17. `[LOW] [BUG]` BookingController.java:129-131 — dead anonymous `new Object() { final List<Object> params ... };` block that is instantiated and discarded; leftover code that does nothing.

18. `[LOW] [BUG]` CustomerBookingController.java:87-88 — `businessId`/`serviceId` default to `0` via `getOrDefault(...,0)`; a booking can be created with businessId=0/serviceId=0 (no validation that they are > 0), producing orphaned rows.

19. `[LOW] [BUG]` CommissionController.java:199 `cancelCommissionByAppointment` returns `void` with default 200 and no not-found handling; every other cancel path in the file returns the updated row or 404. Inconsistent, and always 200 even when nothing matched.

---

## QUALITY

20. `[MEDIUM] [QUALITY]` Widespread: entities / raw `Map<String,Object>` returned instead of response DTOs — BookingController returns `Appointment` (createBooking:174, getById:161, etc.); CustomerBookingController, BusinessController, ClientController, SalesController, AnalyticsController, InvitationController, CommissionController, ShiftController all return `Map`/`List<Map>`; NotificationController.java:28 returns `List<NotificationLog>` (entity). Unstable/over-exposed contract and no compile-time schema.

21. `[MEDIUM] [QUALITY]` No bean-validation constraints on most request DTOs and no `@Valid` at the controller: catalog/dto/ServiceCreateRequest.java (no constraints; ServiceCatalogController.java:48,68 no `@Valid`), staff/dto/StaffCreateRequest.java (no constraints; StaffController.java:96 no `@Valid`), timeoff/dto/CreateTimeOffRequest.java (no constraints; TimeOffController.java:52 no `@Valid`), booking BookingRequest (BookingController.java:554, validated manually), notification/dto/BookingNotificationEvent (NotificationController.java:23 no `@Valid`). Only the auth DTOs use jakarta constraints.

22. `[MEDIUM] [QUALITY]` BookingController.java:174-198 — validation (required fields, email regex `^[^@]+@[^@]+\.[^@]+$`, name/notes length) is hand-rolled per-field and duplicated in updateBooking:307-319. Should be jakarta constraints (`@NotNull`, `@Email`, `@Size`) on the DTO + `@Valid`.

23. `[MEDIUM] [QUALITY]` Money modeled as `double`/`Double`: BookingController.BookingRequest.price is `Double` (line 565); PaymentConfirmationController and SalesController compute subtotal/discount/tip/total with `double` arithmetic (e.g. PaymentConfirmationController.java:43-46, SalesController.java:164-186). Floating-point rounding on currency; use `BigDecimal`.

24. `[MEDIUM] [QUALITY]` Inconsistent verbs/semantics for the same operation across the API: cancel is `PUT /api/bookings/{id}/cancel`, `POST /api/customer/bookings/{id}/cancel`, `DELETE /api/sales/{id}` (soft-cancel), `PUT /api/invitations/{id}/cancel`; approve is offered as **both** `PUT` and `POST` `/api/time-off/{id}/approve` (TimeOffController.java:70,78) and `POST`/`GET` variants of validate (AuthController.java:138,147). No consistent REST convention.

25. `[MEDIUM] [QUALITY]` Duplicated endpoint + logic: "clients for a business" exists twice with divergent code — BookingController.java:391 `GET /api/bookings/business/{id}/clients` and ClientController.java:35 `GET /api/clients/business/{id}` (the DTO-building `toClientDto` is copy-pasted). Divergence risk.

26. `[LOW] [QUALITY]` ServiceCatalogController.java:101-105 — `POST /api/services/{serviceId}/staff/{staffId}` (a relationship assignment) returns `201 CREATED` with a `void`/empty body; unusual for a link operation and provides no resource representation.

27. `[LOW] [QUALITY]` PaymentController.java:42,45 — `createCheckout` returns `Map.of("checkoutUrl","no-payment-required")` (magic string) with HTTP 200 for the "nothing to pay" case instead of a typed response / distinct status; caller must string-match.

28. `[LOW] [QUALITY]` AnalyticsController — ~15 endpoints return hardcoded empty stubs (`Map.of("forecast", List.of())`, `Map.of("averageWaitTime", 0)`, etc., lines 337-459) mixed with real ones; the surface advertises features that return constant placeholder data. `timezone` param silently falls back to UTC on any bad value (lines 52,142,194,...).

29. `[LOW] [QUALITY]` CustomerBookingController.java:97,101,258,262 — times parsed via `t.substring(0,5)` silently truncate seconds/offset; inconsistent with other endpoints that use `LocalTime`/`@DateTimeFormat`. Date/time input formats are inconsistent across controllers (raw `String` + `LocalDate.parse` vs `@DateTimeFormat` vs substring parsing).

---

## FEATURE

30. `[MEDIUM] [FEATURE]` No OpenAPI/Swagger anywhere — pom.xml has no `springdoc`/`springfox` dependency and there is no API doc config. With ~20 controllers and many undocumented raw-`Map` contracts, there is no machine-readable API spec for the web/mobile clients.

31. `[MEDIUM] [FEATURE]` No pagination or sorting on list endpoints returning unbounded rows: BookingController.getBookingsByBusiness:81 / getAllBookings:121 / getClientsByBusiness:391, ClientController.getClientsByBusiness:35, SalesController.getSalesByBusiness:42, InvitationController.getByBusiness:22, CommissionController list endpoints, TimeOffController.getByBusiness:31, catalog list endpoints. No `limit`/`offset`/`Pageable`; only PublicStudioController.listStudios caps results. (Also a PERF issue — see 39.)

32. `[MEDIUM] [FEATURE]` No idempotency on POST creates except BookingController (which has `idempotencyKey`). PaymentConfirmationController `POST /api/payment-confirmation`, SalesController `POST /api/sales`, ClientController create, InvitationController create, StaffController create, ServiceCatalogController create all lack idempotency keys → client retries create duplicate sales/payments/clients. Highest impact on the payment/sale endpoints.

33. `[LOW] [FEATURE]` No request-size limits configured (application.yml has no `spring.servlet.multipart` / `server.max-http-*` limits). `TenantAuthorizationFilter` buffers the full JSON body into memory (CachedBody wrapper) for every POST/PUT — an unbounded body is a DoS/memory vector.

---

## PERF

34. `[MEDIUM] [PERF]` BookingController.getBookingsByBusiness:81 / getAllBookings:121 select the entire appointment history for a business with no `LIMIT`/pagination and map every row to an `Appointment`. Large tenants return huge payloads; combine with the public-alias exposure (#1) for an easy resource-exhaustion path.

35. `[LOW] [PERF]` SalesController.getSalesByBusiness:50-55 and getSaleById:127-145 wrap the primary query in a `try { salesTable } catch (Exception) { appointments }` fallback — a real DB error on the sales path is swallowed and silently re-runs against appointments, masking failures and doubling query cost on every error. Same swallow-and-retry pattern in AnalyticsController.getOverview:61-79.

36. `[LOW] [PERF]` SalesController.createSale:246-257 inserts sale items one row at a time in a loop (`jdbc.update` per item); should be a batch insert. Minor at typical cart sizes.

---

### Notes / non-issues verified
- BookingController overlap SQL (`start_time < ? AND end_time > ?` with params endTime,startTime) is the correct interval-overlap predicate — not a bug.
- PublicStudioController IN-clause string interpolation is built from DB-derived IDs, not user input — safe as commented.
- Stripe webhook is correctly left public and signature-verified (PublicRoutes.java:31), though it always returns 200 even on internal parse failure (PaymentController.java:74-77) — acceptable for webhook semantics.
