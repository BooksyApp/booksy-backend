# Booksy Backend — Persistence / Data Layer Review

Scope: all JPA entities (`model/`), repositories, `@Transactional` usage, Flyway/migration state.
Modules covered: auth, booking, catalog, staff, timeoff, hours, notification.

Legend: `- [SEVERITY] [CATEGORY] file:line — description`

---

## A. Flyway / migration / schema-drift

1. `- [CRITICAL] [BUG] src/main/resources/application.yml:23 — Flyway is enabled and points at classpath:db/migration, but that directory does NOT exist (empty). All real DDL lives under /db/legacy-migrations/*, off the classpath. On a fresh database Flyway migrates nothing, no tables are created, then Hibernate ddl-auto=validate (line 35) throws SchemaManagementException and the app fails to boot. This is the single biggest data-layer risk.`

2. `- [CRITICAL] [BUG] db/legacy-migrations/booking-service/V1__init.sql vs db/legacy-migrations/service-catalog-service/V1__init.sql — the `services` table is CREATEd by TWO different legacy scripts with INCOMPATIBLE column types: booking-service declares `business_id INT` / `category_id INT`; service-catalog declares `business_id BIGINT` / `category_id BIGINT REFERENCES categories(id)`. Because both are `CREATE TABLE IF NOT EXISTS`, whichever runs first wins and the loser silently no-ops. ServiceEntity.businessId is Long (BIGINT); if the INT variant wins, ddl-auto=validate fails on a type mismatch. Consolidating the legacy scripts into one ordered history (the stated goal) must reconcile this first.`

3. `- [HIGH] [QUALITY] db/legacy-migrations/ (whole tree) — migrations were never consolidated onto the classpath. Nine per-service folders (auth, booking, business, business-hours, invitation, notification, service-catalog, staff, time-off) each with their own V1.. numbering. When merged into one `flyway_schema_history`, version numbers collide (every service has a V1__init) and must be renumbered/prefixed; today none of them run at all.`

4. `- [HIGH] [BUG] src/main/java/com/booksy/booking/config/FlywayRepairConfig.java:16-20 — the FlywayMigrationStrategy calls flyway.repair() unconditionally on EVERY startup before migrate(). repair() rewrites checksums and removes failed-migration rows from the history table; running it automatically on every boot masks genuine migration corruption and defeats Flyway's tamper detection. Should be a one-off operational action, not a permanent boot strategy.`

5. `- [MEDIUM] [BUG] src/main/resources/application.yml:28 — baseline-on-migrate:false with an already-populated production DB (tables created by the old per-service migrations). Once real migrations land on the classpath, Flyway will find existing objects with no baseline row and fail. A baseline (or clean history reconciliation) is required for the cutover.`

6. `- [MEDIUM] [QUALITY] src/main/resources/application.yml:35 — ddl-auto=validate is the right call, but combined with finding #1 it converts "no migrations on classpath" from a silent no-op into a hard startup failure. Nothing in the repo tests that entity mappings actually match the legacy SQL, so drift (e.g. Appointment lacks idempotency_key/timezone/created_at columns that the SQL/JDBC layer uses) is undetected until runtime.`

## B. Entities — identity, equals/hashCode, concurrency

7. `- [HIGH] [BUG] booking/model/Appointment.java:19, auth/model/User.java:13, auth/model/RefreshToken.java:17, timeoff/model/TimeOff.java:12 — these entities use Lombok @Data, which generates equals()/hashCode() over ALL fields (including mutable ones and the DB-generated id). For JPA entities this breaks Set/Map membership across the persist lifecycle (hashCode changes when id is assigned on save) and can cause subtle collection bugs. Use a stable id-based equals/hashCode (or @EqualsAndHashCode(onlyExplicitlyIncluded=true)).`

8. `- [HIGH] [PERF] ALL entities — no @Version field anywhere in the codebase (grep confirms zero). There is no optimistic locking. Concurrent edits to the same Staff, ServiceEntity, TimeOff, User, BusinessHours row are last-write-wins and silently clobber each other (e.g. two admins editing the same service, or StaffService.update replacing working hours). High-value rows (appointments, services) need @Version.`

9. `- [MEDIUM] [QUALITY] catalog/model/*.java, staff/model/Staff.java — entities set @CreatedDate/@LastModifiedDate via AuditingEntityListener (auditing IS enabled, BooksyApplication:28), yet the services ALSO manually call entity.setCreatedAt(LocalDateTime.now()) / setUpdatedAt (ServiceCatalogService.java:82-83, 136, 169, 232). Double bookkeeping: the manual value is overwritten by the listener on persist, so the manual sets are dead code and mislead readers.`

## C. Enum / type modeling

10. `- [MEDIUM] [QUALITY] booking/model/Appointment.java:49,63 (status, paymentStatus), auth/model/User.java:39 (role), hours/model/BusinessHours.java:33 & staff/model/StaffWorkingHours.java:25 & timeoff (dayOfWeek), catalog price_type/service_type — every enumerable value is persisted as a free-form String with no @Enumerated and no bean validation. Invalid values are only caught by DB CHECK constraints (status/payment_status, added in booking V3) if that migration runs; role, priceType, serviceType, dayOfWeek have no such guard. Typos become silently persisted bad data. dayOfWeek should map to java.time.DayOfWeek.`

11. `- [HIGH] [BUG] booking/controller/BookingController.java:565 (BookingRequest.price is Double) & :293 — monetary value flows through the API as a double. The entity/DB use BigDecimal(10,2) (correct), but the DTO down-converts to Double and back (BigDecimal.valueOf(request.price())), reintroducing binary floating-point rounding for money. The request contract for price should be BigDecimal end-to-end.`

12. `- [MEDIUM] [QUALITY] Appointment.java:28-38 — businessId/staffId/serviceId are primitive `int`, and clientId is Integer, whereas every other module models these same identifiers as Long/BIGINT (Staff.businessId, ServiceEntity.businessId, TimeOff.staffId all Long). Cross-module type inconsistency for the same logical keys; ints will overflow at 2.1B and force casts like `(int)(long)` seen in ServiceCatalogService:53 and TimeOffService:161.`

## D. Timezone / temporal columns

13. `- [HIGH] [BUG] User.java:50-53, RefreshToken.java:29-33, TimeOff.java:60-67, all catalog/staff/hours entities — every timestamp is LocalDateTime populated with LocalDateTime.now() (server local time), mapped to TIMESTAMP WITHOUT TIME ZONE. There is no fixed zone. RefreshToken.expiresAt comparisons (AuthService.java:119) and appointment ordering become wrong/ambiguous across DST or if the server zone changes. Use Instant + timestamptz (or at minimum pin the app to UTC).`

14. `- [MEDIUM] [BUG] db/legacy-migrations/booking-service/V3__constraints_and_timezone.sql:19 adds appointments.timezone VARCHAR DEFAULT 'UTC', but neither the Appointment entity nor BookingController's SELECT/INSERT ever reads or writes it. The intended per-appointment timezone is dead: all times are stored as bare LocalTime/LocalDate with no zone, so a booking's wall-clock time is un-anchored.`

## E. Repositories — pagination, N+1, missing indexes

15. `- [HIGH] [PERF] catalog/service/ServiceCatalogService.java:271 — deleteCategory() calls serviceRepository.findAll() (EVERY service of EVERY tenant) then filters by categoryId in memory. Unbounded, cross-tenant table scan on a hot path. Should be a repository query findByCategoryId(id).`

16. `- [HIGH] [PERF] catalog/service/ServiceCatalogService.java:402-407 (toDto) — for each ServiceEntity, toDto() fires categoryRepository.findById() AND assignmentRepository.findByServiceId(). getServicesByBusiness()/getPublicServicesByBusiness() map this over the whole list → classic N+1 (2 extra queries per service). Batch-load categories and assignments once, or use a join/@EntityGraph.`

17. `- [HIGH] [PERF] booking/service/AvailabilityCalculationService.java:187,313,345 — getStaffDetailsSync(staffId) is a blocking WebClient .block() call invoked per-staff, and calculateAvailableSlotsForStaff/isStaffAvailable each call it AGAIN for the same staff on the same date (redundant fetch). Inside calculateServiceAvailability it runs per staff × per date (daysAhead loop, line 63). N+1 blocking I/O on the availability hot path; @Cacheable("staffDetails") only partly mitigates within a request.`

18. `- [MEDIUM] [PERF] booking/service/AvailabilityCalculationService.java:443-445 — getAllStaffTimeOff() does Flux.fromIterable(staffIds).flatMap(id -> timeOffClient.getStaffTimeOff(id, date, date)): one time-off round-trip per staff member per date instead of a single batched query. N+1 over the network.`

19. `- [HIGH] [PERF] staff/service/StaffService.java:51 — getAllActive(null) calls staffRepository.findAll() then filters isActive in memory: unbounded, loads all tenants' staff. No Pageable variant exists on any repository; every list endpoint (bookings, services, staff, sales) returns unbounded collections.`

20. `- [MEDIUM] [PERF] booking/controller/BookingController.java:95-98,153 & catalog/staff repos — no pagination anywhere. getAllBookings / getBookingsByBusiness / getBookingsByStaff return every matching appointment with no LIMIT; a busy business's full history is materialized per request.`

21. `- [MEDIUM] [PERF] booking/repository/AppointmentRepository.java:23 — findByClientEmailOrderByAppointmentDateDescStartTimeDesc(email) has no supporting index; booking-service V1 indexes business_id/staff_id/appointment_date/status but NOT client_email, so this is a full table scan + filesort.`

22. `- [MEDIUM] [PERF] timeoff/model/TimeOff — the time_off table (time-off-service/V1) has NO indexes at all, yet the repo queries by (staffId,dateRange), businessId, and (businessId,staffId,date) — TimeOffRepository.java:15-30. Add indexes on business_id, staff_id, and (staff_id, start_date, end_date).`

23. `- [MEDIUM] [PERF] notification/repository/NotificationLogRepository.java:12,14 & quick_sale_items/addons — NotificationLog is queried by booking_id and status with no index on notification_log; QuickSaleItem/Addon queried by business_id with no index declared. Add covering indexes.`

24. `- [LOW] [QUALITY] hours/model/BusinessHours.java:15-18 & staff_working_hours & business_hours SQL — BusinessHours declares its UNIQUE(business_id, day_of_week) in the entity, but StaffWorkingHours does NOT declare its UNIQUE(staff_id, day_of_week) even though the SQL has it. Inconsistent: entity-level constraint declaration should match the DB so ddl validation and readers agree.`

## F. Transactions

25. `- [HIGH] [PERF] catalog/service/ServiceCatalogService.java:29-55, timeoff/service/TimeOffService.java:32-50 — all read methods (getServiceById, getServicesByBusiness, getStaffForService, getCategoriesByBusiness, getAddonsByBusiness, getQuickSaleItems, and every TimeOff getter) have NO @Transactional. With open-in-view=false each repository call runs in its own auto-commit transaction/connection; the N+1 in toDto (#16) therefore also opens/closes N+1 separate transactions. Reads should be @Transactional(readOnly=true) to share one connection and get read consistency. (StaffService and BusinessHoursService do this correctly — inconsistent across modules.)`

26. `- [MEDIUM] [BUG] booking/controller/BookingController.java:173 & SalesController.java:152 — @Transactional is placed on controller methods. Only createBooking is transactional; updateBooking/cancelBooking/deleteBooking/confirmBooking (JdbcTemplate multi-statement flows that also publish WebSocket events and call notificationClient) are NOT transactional, so a partial failure (e.g. update succeeds, re-fetch fails) leaves inconsistent state and still emits events. Transaction boundaries belong in a service layer, not controllers.`

27. `- [MEDIUM] [BUG] notification/service/NotificationService.java:63-80 — sendBookingNotification performs the external mailSender.send() and the logRepository.save() with no transactional boundary and no separation; the blocking SMTP send happens inside the request thread of the booking flow (BookingController.createBooking → notificationClient) after the appointment INSERT. A slow SMTP server stalls booking creation. Notification persistence + delivery should be async/after-commit.`

## G. Referential integrity / cascade / cross-module

28. `- [MEDIUM] [QUALITY] booking/model/Appointment.java — appointments has no FK to services, staff, or business (all stored as bare int columns, no @ManyToOne, no DB REFERENCES in booking V1). Orphaned appointments (deleted service/staff) are possible; ServiceCatalogService.deleteCategory only nulls categoryId on services but nothing protects appointments.service_id. Denormalized snapshot columns (service_name, price) partly compensate but referential integrity is absent.`

29. `- [HIGH] [BUG] staff/service/StaffService.java:183 — deactivate() fires a cancel request to a HARD-CODED microservice URL `http://booking-service:8084/...` that no longer exists in the monolith (services were collapsed; app is a single process on 8080). The call always fails (caught & logged as warn), so future appointments of a deactivated staff member are NEVER cancelled — a real data-consistency bug, not just dead code. Should be a direct in-process call.`

30. `- [LOW] [QUALITY] auth/repository/RefreshTokenRepository.java:16-20 — @Transactional on individual repository delete methods (deleteByUserId, deleteByExpiresAtBefore) works but is the only place transactions are declared at the repo layer; combined with service-layer @Transactional this fragments the transaction model. Also there is no scheduled job invoking deleteByExpiresAtBefore, so expired refresh_tokens accumulate unbounded (RefreshToken rows are only deleted on explicit logout/rotation).`

## H. Column nullability / constraints

31. `- [MEDIUM] [BUG] booking/model/Appointment.java:40-49 — appointment_date, start_time, end_time, status have NO nullable=false and no @Column constraint, and booking V1 SQL also leaves them nullable. A booking with null date/time is structurally allowed at the DB level; only ad-hoc controller checks (BookingController:175) guard it. Core scheduling columns should be NOT NULL.`

32. `- [LOW] [QUALITY] catalog/model/Addon.java:36 & QuickSaleItem.java:42 & ServiceEntity.java:43 — price is nullable BigDecimal with no NOT NULL and no server-side default; a service/addon can be persisted with a null price, and downstream money math (SUM(price) in BookingController.getClientsByBusiness:397, quick-sale copy) then silently treats null. Decide on NOT NULL DEFAULT 0 or enforce presence.`

33. `- [LOW] [QUALITY] auth/model/RefreshToken.java:26 — token column is length=512 UNIQUE, but AuthService stores only a SHA-256 hex digest (64 chars). Over-provisioned and, more importantly, the raw-vs-hash intent isn't enforced by the schema; a 512-char unique index on a column that only ever holds 64 chars is wasteful (minor).`

34. `- [LOW] [BUG] notification/service/NotificationService.java:26 vs application.yml:110 — @Value default for notification.email.enabled is `true` in code but the yml sets it to `false`; if the property key is ever renamed/removed the code silently flips to sending real email. Defaults should agree.`

## I. Misc data-handling

35. `- [LOW] [BUG] booking/controller/BookingController.java:56 — appointmentRowMapper does appointment.setClientId(rs.getInt("client_id")); rs.getInt returns 0 for SQL NULL. Combined with the query's COALESCE(client_id,0), a genuinely null/absent client is indistinguishable from client id 0. Use getObject/wasNull to preserve null.`

36. `- [LOW] [QUALITY] booking/controller/BookingController.java:129-131 — a stray anonymous `new Object(){ ... params ... };` block is dead code (its params list is discarded and immediately re-declared on line 132). Harmless but signals copy-paste churn in the hand-written SQL builder that replaced JPA here.`

37. `- [LOW] [PERF] catalog/service/ServiceCatalogService.java:184-190,202-210 — getServiceIdsForStaff/setStaffServices load ALL active services for the business into a Set purely to filter assignment rows in memory on every call; a single join query (assignments ⋈ services WHERE business_id=?) would avoid materializing the full catalog.`
