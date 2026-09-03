# Deep Review — Catalog / Notification / Payment / Integrations

Scope: `com.booksy.catalog` (20), `com.booksy.notification` (7), `com.booksy.payment.CommissionController`,
booking-side payment/notification integration (`PaymentService`, `PaymentController`,
`PaymentConfirmationController`, `NotificationClient`, `ServiceCatalogClient`, `WebClientConfig`).
Tenant model reviewed via `platform.security.TenantAuthorizationFilter` + `PublicRoutes`.

Key filter behavior: `TenantAuthorizationFilter` resolves the target businessId ONLY from
(a) `/business/{id}` path segment, (b) `?businessId=`, (c) configured `tenant.mappings` table lookups,
or (d) a `businessId` field in the JSON body. If none resolve, **no ownership check runs**. Many
catalog/commission/payment routes expose a bare `/{id}` with no businessId → the filter passes them
through, and the service layer often does not re-check ownership either → IDOR.

---

## SECURITY

1. [HIGH] [SECURITY] catalog/service/ServiceCatalogService.java:143-149 (`deactivateService`) + controller ServiceCatalogController.java:88-92 (`DELETE /api/services/{id}`) — Soft-deletes ANY service by id with **zero ownership check**. Route has no `/business/` segment and no body, so `TenantAuthorizationFilter` can't resolve a businessId and lets it through; the service method never compares `entity.getBusinessId()`. Any authenticated business owner can deactivate any other tenant's services. Cross-tenant destructive IDOR.

2. [HIGH] [SECURITY] catalog/service/ServiceCatalogService.java:110-140 (`updateService`) — Ownership is enforced only `if (req.businessId() != null)`. The `PUT /api/services/{id}` route (controller:67) passes the body straight through; a client that simply omits `businessId` bypasses BOTH the filter (nothing to resolve) and the service-layer guard → can edit price/name/visibility of any tenant's service by id. Price tampering + cross-tenant write.

3. [HIGH] [SECURITY] catalog/service/ServiceCatalogService.java:320-354 (`updateAddon`/`deleteAddon`) — Both take `businessId` but never use it to verify the addon belongs to that business (unlike `updateCategory` which does check). Routes are `/api/addons/{id}/business/{businessId}`; the filter only confirms the caller owns the path `businessId`, so owner of business A can mutate/delete business B's addon via `/api/addons/{B_addon_id}/business/{A}`. IDOR.

4. [HIGH] [SECURITY] catalog/controller/ServiceCatalogController.java:101-111 (`assignStaff`/`removeStaff`, `/api/services/{serviceId}/staff/{staffId}`) — No `/business/` segment → filter resolves no tenant; service methods (`assignStaffToService`/`removeStaffFromService`) do no ownership check. Any authenticated user can attach/detach arbitrary staff to arbitrary services across tenants.

5. [HIGH] [SECURITY] payment/CommissionController.java:118-159,189-203 — `PUT /api/commission-rules/{id}`, `/deactivate`, `DELETE /api/commission-rules/{id}`, `PUT /api/commissions/{id}/cancel` operate on a bare id with no businessId in path and a `Map` body that need not contain one → filter can't scope, and the SQL is `WHERE id = ?` only. Cross-tenant read/modify/delete of commission rules and commission records (IDOR).

6. [HIGH] [SECURITY] booking/controller/PaymentController.java:26-46 (`POST /api/payments/checkout/{bookingId}`) — No tenant scoping: fetches `price, client_email` for ANY bookingId and starts a Stripe session for it. Any authenticated user enumerates bookings to leak client emails + prices and mint checkout sessions for other tenants' bookings.

7. [HIGH] [SECURITY] booking/controller/PaymentController.java:26-30 — `successUrl`/`cancelUrl` are user-supplied `@RequestParam` passed unvalidated into Stripe `setSuccessUrl/CancelUrl`. Open-redirect / phishing vector (attacker crafts a checkout link that redirects the payer to an attacker site post-payment). Should validate against an allowlist of app origins.

8. [HIGH] [SECURITY] booking/controller/PaymentConfirmationController.java:41-46 — Sale total is computed from **client-supplied** `unitPrice`/`quantity`/`discount`/`tip`, never validated against the catalog service price. A caller can post `unitPrice=0` (or arbitrary discounts) to record a paid sale for nothing and flip the appointment to PAID/COMPLETED. Price-tampering / revenue integrity.

9. [MED] [SECURITY] catalog/service/ServiceCatalogService.java:363-383 (`updateQuickSaleItems`) — `serviceRepository.findById(serviceId)` looks up services globally with no `businessId` filter, so a business can inject another tenant's service (name/price/duration copied) into its own quick-sale list. Cross-tenant data pull.

10. [MED] [SECURITY] catalog/service/ServiceCatalogService.java:57-87 (`createService`) — No validation that `categoryId` belongs to `businessId`; a service can be created referencing another tenant's category id. Also `businessId` itself is never null-checked here (a null businessId row can be created via the plain `POST /api/services` path when body omits it).

11. [MED] [SECURITY/PRIVACY] notification/service/NotificationService.java:57,72 — Logs recipient email at INFO on every send ("Would send… to {email}", "Sent … to {email}"). PII (email) in application logs. Combined with NotificationLog persisting full email+phone+body (model NotificationLog.java:24-40), PII retention/exposure with no redaction or TTL.

12. [MED] [SECURITY] catalog/exception/GlobalExceptionHandler.java:17-21 — The catch-all handler returns raw `ex.getMessage()` as the 500 body. Leaks internal detail (SQL fragments, class messages) to clients. Also this `@RestControllerAdvice` lives in the catalog package but applies app-wide, so it globally overrides error handling for all modules.

13. [LOW] [SECURITY] booking/controller/PaymentController.java:57 — `new ObjectMapper()` re-parses the raw webhook body instead of using the already-verified Stripe `Event` object; trusting hand-parsed JSON after signature check is fragile (and a fresh ObjectMapper per request is wasteful).

---

## BUG

14. [HIGH] [BUG] notification/service/NotificationService.java:37-46 — `switch(eventType)` has only `BOOKING_CANCELLED` + `default`. `BOOKING_UPDATED` (documented in BookingNotificationEvent.java:7) falls into `default` and sends a **"Booking Confirmed"** email. Reschedules/updates notify customers as brand-new confirmations.

15. [HIGH] [BUG] booking/service/NotificationClient.java:22,86-96 — The booking module sends notifications by HTTP POST to `${services.notification.url:http://notification-service:8090}` — a non-existent external microservice URL in this monolith — instead of calling the in-process `NotificationService`. The call is fire-and-forget (`onErrorComplete().subscribe()`), so in the monolith **every booking-confirmed/cancelled email is silently dropped**. Notifications are effectively non-functional.

16. [HIGH] [BUG] payment/CommissionController.java + booking/controller/PaymentConfirmationController.java:123 — Commissions are **never calculated or inserted** anywhere. CommissionController only does rule CRUD + reads/cancel on the `commissions` table; PaymentConfirmationController explicitly returns `commissions: []` with comment "No commission calculation without payment-service". The whole commission feature is dead: rules are stored but no earnings are ever produced. Major functional gap.

17. [HIGH] [BUG] booking/controller/PaymentController.java:74-77 — Webhook swallows all exceptions and returns `200 "received"` even when the DB update to mark PAID fails. Stripe treats 200 as success and will **not retry**, so a transient DB error permanently loses the payment status. Should return 5xx on processing failure so Stripe redelivers.

18. [HIGH] [BUG] booking/controller/PaymentController.java:60-72 & PaymentConfirmationController.java — No idempotency on payment side effects. Stripe delivers webhooks at-least-once (and there's no event-id dedupe table); `POST /api/payment-confirmation` has no idempotency key, so a double submit creates **two `sales` rows + two line-item sets** and double-marks the appointment. `bill_number = "BILL-" + System.currentTimeMillis()` is not unique under concurrency, and `bill_id` is a fresh random UUID each call, so duplicates aren't even detectable after the fact.

19. [HIGH] [BUG] booking/controller/PaymentConfirmationController.java:43-46,88,96 — Money math uses `double` (`subtotal`, `discountAmount`, `tipAmount`, `total`, `unitPrice*qty`) then stores into `DECIMAL(10,2)`. Floating-point rounding errors accumulate on totals/line items. Should be `BigDecimal` with explicit scale/RoundingMode. (Contrast catalog, which correctly uses BigDecimal.)

20. [MED] [BUG] booking/service/PaymentService.java:54 — `amount.multiply(BigDecimal.valueOf(100)).longValue()` truncates toward zero. A price like 10.005 (or any value with >2 dp arriving from an untyped source) silently drops sub-cent amounts; should `setScale(2, HALF_UP)` / `movePointRight(2)` with rounding before `longValueExact`.

21. [MED] [BUG] booking/controller/PaymentConfirmationController.java:169-173 (`toDoubleOrNull`) — Returns `null` whenever the value equals `0.0`, conflating "absent" with "zero". A legitimate `splitCashAmount=0` / `splitCardAmount=0` / `changeAmount` is stored as NULL, corrupting split-payment records.

22. [MED] [BUG] booking/controller/PaymentConfirmationController.java:46 — `total = subtotal - discountAmount + tipAmount` has no floor; a discount larger than subtotal+tip produces a **negative sale total** with no validation, which then also drives the PAID/COMPLETED appointment update.

23. [MED] [BUG] booking/controller/PaymentConfirmationController.java:90-98 — Line-item inserts are wrapped in `catch (Exception ignored)`. A failure inserting `sale_items` leaves the `sales` header committed with missing/partial line items (silent data loss). Not run in a single transaction with the header (controller is not `@Transactional`; each `jdbc.update` autocommits).

24. [MED] [BUG] catalog/service/ServiceCatalogService.java:302-346 (`createAddon`/`updateAddon`) — `new BigDecimal(body.get("price").toString())` throws `NumberFormatException` on non-numeric input → surfaces as a 500 (via GlobalExceptionHandler) instead of 400. No negative-price validation on addons either, though `createService`/`updateService` reject negative prices — inconsistent validation.

25. [LOW] [BUG] payment/CommissionController.java:118-135 (`updateRule`) — COALESCE pattern means passing `staffId=null` can never clear `staff_id` back to NULL (i.e. convert a staff-specific rule to a global/default rule); the field is stuck once set.

26. [LOW] [BUG] catalog/service/ServiceCatalogService.java:53 (`getStaffForService`) — Returns fabricated staff: `new StaffRefDto((int)(long) a.getStaffId(), "Staff " + a.getStaffId(), null, null)`. The API serves placeholder names/nulls instead of real staff data; `(int)(long)` also truncates staffIds > Integer.MAX_VALUE.

---

## PERF

27. [MED] [PERF] catalog/service/ServiceCatalogService.java:268-278 (`deleteCategory`) — Loads `serviceRepository.findAll()` (EVERY service of EVERY tenant) into memory and filters by categoryId in Java. Also `findByCategoryIdAndIsActiveTrue(id)` on line 269 is fetched into `services` and never used (dead query). Should be a single `findByCategoryId(id)` repo method + bulk update.

28. [MED] [PERF] catalog/service/ServiceCatalogService.java:402-417 (`toDto`) — N+1: for each service in a list it issues `categoryRepository.findById(...)` and `assignmentRepository.findByServiceId(...)`. Listing a business's services runs 1 + 2N queries. Batch-load categories and assignments instead.

29. [MED] [PERF] catalog — No pagination anywhere. `getServicesByBusiness`, `getPublicServicesByBusiness`, `getCategoriesByBusiness`, `getAddonsByBusiness`, `getQuickSaleItems`, `getServicesByCategory`, and `NotificationController.getByBooking` all return unbounded lists. Large tenants / high-volume booking logs will blow up response size and memory.

30. [MED] [PERF] notification/service/NotificationService.java:63-73 — `mailSender.send()` (blocking SMTP) runs synchronously in the request thread of `POST /api/notifications/booking-event`; not `@Async`, no queue/executor. Under SMTP latency the endpoint blocks a servlet thread per notification. Should be async / queued.

31. [LOW] [PERF] booking/service/ServiceCatalogClient.java:33,50 — Logs every successful retrieval at WARN ("Retrieved staff…", "Retrieved service…") and errors via `System.out.println`. Wrong levels flood WARN logs on the hot path and bypass the logging framework.

---

## FEATURE (gaps / missing resilience)

32. [MED] [FEATURE] notification/service/NotificationService.java — No idempotency/dedupe key: the same `BookingNotificationEvent` (same bookingId+type) can be delivered repeatedly (booking retry, at-least-once upstream) → duplicate customer emails. No unique constraint on NotificationLog to prevent it.

33. [MED] [FEATURE] notification/service/NotificationService.java:74-80 — FAILED sends are logged to the table but never retried; there is no scheduled re-send, backoff, or dead-letter handling. A transient SMTP blip permanently loses the notification.

34. [MED] [FEATURE] notification/service/EmailTemplateService.java — No i18n/localization (hardcoded English) and the currency is a hardcoded `$` with `%.2f` (line 24) regardless of the booking's actual currency. International tenants get wrong currency symbol + English-only mail. Plain-text only (no HTML/multipart).

35. [MED] [FEATURE] notification — SMS/push never implemented. `recipientPhone` is captured and persisted (NotificationLog.java:27, event.clientPhone) but only email is ever sent; the DTO/log imply multi-channel that doesn't exist.

36. [MED] [FEATURE] catalog — No currency or tax fields on `ServiceEntity`/`Addon`/`QuickSaleItem`; `PaymentService` hardcodes `"usd"`. No tax/VAT handling anywhere in pricing, checkout, or sale confirmation. Blocks multi-currency and any jurisdiction with tax.

37. [MED] [FEATURE] booking/service/NotificationClient.java — Unlike `ServiceCatalogClient` (which has `@CircuitBreaker` + fallback), `NotificationClient` has no circuit breaker, no retry, and no dead-letter; failures are only `log.warn`. No resilience on the notification egress.

38. [LOW] [FEATURE] catalog/service/ServiceCatalogService.java:291-293 (`getComboItems`) — Permanent stub returning `List.of()`; combo/package services are advertised in the API contract but unimplemented.

39. [LOW] [FEATURE] catalog/service/ServiceCatalogService.java:57-87 — No image/photo support or URL validation for services; `color` is a free-form string with no format (`#RRGGBB`) validation.

---

## QUALITY

40. [MED] [QUALITY] payment/CommissionController.java:31-73 (`@PostConstruct ensureSchema`) + booking/controller/PaymentConfirmationController.java:129-149 (`createSalesTable` at request time) — Raw `CREATE TABLE` DDL executed from application code (startup and, worse, lazily inside a request handler) instead of Flyway migrations. Schema drift, no versioning, DDL-in-request-path, and two concurrent first requests can race on table creation. The repo already configures Flyway (`classpath:db/migration`) — these tables should be migrations.

41. [LOW] [QUALITY] payment/CommissionController.java:34-48 — `commission_rules` has both `category_id BIGINT` and `category VARCHAR(50)` (plus `service_id`, `staff_id`); redundant/overlapping targeting columns with no constraints on precedence. Confusing rule resolution model. No validation that PERCENTAGE `value` is within 0–100 or non-negative.

42. [LOW] [QUALITY] catalog/model/Category.java:33-35 — Only `@CreatedDate createdAt`; no `updatedAt`. `updateCategory` mutates rows with no audit of modification time (Service/Addon/QuickSale all have `updatedAt`).

43. [LOW] [QUALITY] catalog/service/ServiceCatalogService.java:256-279 (`deleteCategory`) — Inconsistent delete strategy: category is **hard-deleted** (`categoryRepository.deleteById`) while services/addons are **soft-deleted** (`isActive=false`). Mixed model makes recovery/audit inconsistent; a hard delete also loses history.

44. [LOW] [QUALITY] catalog — Heavy use of fully-qualified inline names (`java.util.List`, `org.springframework...ResponseStatusException`) throughout ServiceCatalogService despite existing imports; and controllers accept untyped `Map<String,Object>` bodies for categories/addons (no DTO, no bean validation, manual casting). Reduces readability and loses `@Valid` validation.

45. [LOW] [QUALITY] payment/CommissionController.java:10-11 — Unused imports (`java.sql.Date`, `java.time.LocalDate`); `commission_date` column is defined but never written (no insert path exists), so commission history has no usable date.

---

Total findings: 45 (SECURITY 13, BUG 13, PERF 5, FEATURE 8, QUALITY 6).
