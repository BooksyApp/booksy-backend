package com.booksy.booking.controller;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.List;
import java.util.Map;

import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.booking.dto.BookingConflict;
import com.booksy.booking.model.Appointment;
import com.booksy.booking.service.BookingAppointmentService;
import com.booksy.booking.service.BookingAppointmentService.BookingRequestValues;
import com.booksy.booking.service.BookingAppointmentService.OverrideInfo;
import com.booksy.booking.service.BookingAppointmentService.ServiceSnapshot;
import com.booksy.booking.service.BookingConflictException;
import com.booksy.booking.service.BookingOverridePolicy;
import com.booksy.booking.service.BookingOverridePolicy.OverrideRequest;
import com.booksy.booking.service.BookingScheduleValidator;
import com.booksy.booking.service.BookingStateMachine;
import com.booksy.booking.service.BusinessClientDirectory;
import com.booksy.notification.api.BookingNotification;
import com.booksy.notification.api.BookingNotificationApi;
import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.PublicIdKind;
import com.booksy.platform.web.PageBounds;

@RestController
// Admin/owner booking management. Tenant-owned: every route here is authenticated
// and ownership-checked by TenantAuthorizationFilter via the /api/bookings mapping.
//
// The legacy /api/public/bookings alias (a gateway-era RewritePath) was removed: the
// /api/public/ prefix is treated as unauthenticated by PublicRoutes/EdgeAuthenticationFilter,
// which exposed this whole controller — list/read/update/confirm/cancel/delete of any
// business's appointments — anonymously (#36). Customer-facing booking flows have their
// own tenant-exempt home at /api/customer/bookings (CustomerBookingController).
//
// #72: SQL lives in BookingAppointmentService; this class does request validation, the
// DTO→entity mapping and the post-commit websocket/notification side-effects.
@RequestMapping("/api/bookings")
public class BookingController {

    /** Admin switches (feature_flags) and the online-payment switch: closed = 403, shown as "Tezliklə". */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.booksy.platform.features.FeatureGate features;

    private void requireFeature(String key, Long businessId) {
        if (features != null) features.require(key, businessId);
    }


    private final SimpMessagingTemplate messagingTemplate;

    /** UUID phase 2 live-calendar push (public-id topics); null only in unit tests. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.booksy.booking.service.AppointmentTopics appointmentTopics;
    private final BookingNotificationApi bookingNotifications;
    private final BookingScheduleValidator scheduleValidator;
    private final BusinessClientDirectory businessClients; // #153
    private final BookingAppointmentService appointments;
    private final org.springframework.jdbc.core.JdbcTemplate jdbc;   // salon/staff names for the email
    private final com.booksy.business.api.BusinessPolicyApi businessPolicyApi;
    private final com.booksy.booking.service.WaitlistService waitlist;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.booksy.notification.api.SalonPushApi salonPush;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.booksy.booking.service.CustomerBookingService customerBookingService;   // moves a whole visit
    private final com.booksy.booking.api.BookingRefs bookingRefs;
    private final BookingOverridePolicy overridePolicy;
    private final com.booksy.platform.audit.AuditLogService audit;
    // FG-W3-01: the same planner the customer's package booking uses, so the salon and the web agree.
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.booksy.booking.service.PackagePlanner packagePlanner;
    // FG-W6-02: the one place that keeps a deposit, charges the saved card or records the fee as owed.
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.booksy.booking.service.CancellationFeeService cancellationFees;

    public BookingController(SimpMessagingTemplate messagingTemplate,
                             BookingNotificationApi bookingNotifications,
                             org.springframework.jdbc.core.JdbcTemplate jdbc,
                             com.booksy.booking.service.WaitlistService waitlist,
                             com.booksy.booking.api.BookingRefs bookingRefs,
                             BookingScheduleValidator scheduleValidator,
                             BusinessClientDirectory businessClients,
                             BookingAppointmentService appointments,
                             com.booksy.business.api.BusinessPolicyApi businessPolicyApi,
                             BookingOverridePolicy overridePolicy,
                             com.booksy.platform.audit.AuditLogService audit) {
        this.overridePolicy = overridePolicy;
        this.audit = audit;
        this.messagingTemplate = messagingTemplate;
        this.bookingNotifications = bookingNotifications;
        this.jdbc = jdbc;
        this.waitlist = waitlist;
        this.bookingRefs = bookingRefs;
        this.scheduleValidator = scheduleValidator;
        this.businessClients = businessClients;
        this.appointments = appointments;
        this.businessPolicyApi = businessPolicyApi;
    }

    @GetMapping("/business/{businessId}")
    public List<Appointment> getBookingsByBusiness(
            @PathVariable long businessId,
            @RequestParam(required = false) LocalDate date,
            @RequestParam(required = false) LocalDate startDate,
            @RequestParam(required = false) LocalDate endDate,
            @RequestParam(required = false) Integer limit,
            @RequestParam(required = false) Integer offset,
            @org.springframework.web.bind.annotation.RequestAttribute(
                    name = com.booksy.platform.security.TenantAuthorizationFilter.STAFF_SCOPE_ATTR,
                    required = false) Long staffScope) {
        var p = PageBounds.of(limit, offset); // #157
        if (staffScope != null) {
            // A team member signed in with the STAFF role sees their own column only.
            return appointments.listByStaff(staffScope,
                    date != null ? date : startDate, date != null ? date : endDate,
                    p.limit(), p.offset());
        }
        return appointments.listByBusiness(businessId,
                date != null ? date : startDate, date != null ? date : endDate,
                p.limit(), p.offset());
    }

    @GetMapping("/staff/{staffId}")
    public List<Appointment> getBookingsByStaff(
            @PathVariable @IdOf(PublicIdKind.STAFF) long staffId,
            @RequestParam(required = false) LocalDate date,
            @RequestParam(required = false) LocalDate startDate,
            @RequestParam(required = false) LocalDate endDate,
            @RequestParam(required = false) Integer limit,
            @RequestParam(required = false) Integer offset) {
        var p = PageBounds.of(limit, offset); // #157
        return appointments.listByStaff(staffId,
                date != null ? date : startDate, date != null ? date : endDate,
                p.limit(), p.offset());
    }

    @GetMapping
    public List<Appointment> getAllBookings(
            @RequestParam(required = true) Integer businessId,
            @RequestParam(required = false) @IdOf(PublicIdKind.STAFF) Integer staffId,
            @RequestParam(required = false) LocalDate date,
            @RequestParam(required = false) LocalDate startDate,
            @RequestParam(required = false) LocalDate endDate,
            @RequestParam(required = false) Integer limit,
            @RequestParam(required = false) Integer offset,
            @org.springframework.web.bind.annotation.RequestAttribute(
                    name = com.booksy.platform.security.TenantAuthorizationFilter.STAFF_SCOPE_ATTR,
                    required = false) Long staffScope) {
        var p = PageBounds.of(limit, offset); // #157
        // ROLES-2026-12: a team member who sees only their own calendar gets only their column here too.
        if (staffScope != null) staffId = staffScope.intValue();
        return appointments.listFiltered(businessId, staffId,
                date != null ? date : startDate, date != null ? date : endDate,
                p.limit(), p.offset());
    }

    // Fetch a single appointment by id. The admin calendar's detail view calls
    // GET /api/appointments/{id} (rewritten to /api/bookings/{id}); without this
    // handler the request had no mapping and surfaced as a 500. Tenant ownership
    // is already enforced by TenantAuthorizationFilter for this path.
    @GetMapping("/{bookingId}")
    public Appointment getBookingById(@PathVariable("bookingId") String bookingRef) {
        long bookingId = bookingRefs.resolve(bookingRef);
        return appointments.getOrThrow(bookingId);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    public Appointment createBooking(
            @jakarta.validation.Valid @RequestBody BookingRequest request,
            @RequestHeader(value = "X-User-Id", required = false) String userIdHeader,
            @RequestAttribute(name = com.booksy.platform.security.TenantAuthorizationFilter.BOOKING_OVERRIDE_ATTR,
                    required = false) Boolean canOverride) {
        if (request.seriesId() != null) requireFeature("recurring", (long) request.businessId());
        validateWindow(request);
        // Validate appointment date/time is not in the past (#152) — in the salon's own clock
        // (LR-09): the server runs UTC, so at 07:00 in Baku a 05:00 slot read as "future".
        LocalDateTime salonNow = com.booksy.booking.service.SalonClock.nowAt(jdbc, request.businessId());
        if (request.appointmentDate().isBefore(salonNow.toLocalDate())
                || (request.appointmentDate().isEqual(salonNow.toLocalDate())
                        && request.startTime().isBefore(salonNow.toLocalTime()))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Cannot create bookings in the past");
        }
        if (request.notes() != null && request.notes().length() > 2000) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "notes exceeds 2000 characters");
        }
        // #47/#248/#150: every schedule rule the request breaks, as one structured list. A salon
        // user with BOOKING_OVERRIDE may confirm and save anyway (never on the customer path).
        appointments.lockStaffDay(request.staffId(), request.appointmentDate());   // serialise this staff-day's writes
        List<BookingConflict> conflicts = collectConflicts(request, null);
        boolean permitted = Boolean.TRUE.equals(canOverride);
        BookingOverridePolicy.Outcome outcome = overridePolicy.decide(conflicts, request.override(), permitted);
        OverrideInfo override = outcome == BookingOverridePolicy.Outcome.OVERRIDDEN
                ? overrideInfo(request.override(), userIdHeader) : null;

        // Idempotency: return the existing booking if the same key was already processed.
        if (request.idempotencyKey() != null && !request.idempotencyKey().isBlank()) {
            Appointment prior = appointments.findByIdempotencyKey(request.idempotencyKey());
            if (prior != null) return prior;
        }

        Appointment created = toAppointment(0L, request);
        created.setSeriesId(request.seriesId());
        // #251/#273: the service must exist for this business and be active — a foreign or
        // deactivated serviceId is a 422, never a silent fallback to the client's price.
        ServiceSnapshot snapshot = appointments.serviceSnapshot(created.getBusinessId(), created.getServiceId());
        if (snapshot == null) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "Unknown or inactive service " + request.serviceId() + " for this business");
        }
        created.setServiceName(snapshot.name());
        created.setPrice(appointments.staffPrice(created.getServiceId(), created.getStaffId(), snapshot.price()));   // FG-W2-02
        if (request.clientName() != null && !request.clientName().isBlank()) {
            created.setClientName(request.clientName().trim());
        }
        // H-01: a visitId may only join a visit of this salon. Visit-wide reads and partial
        // cancels key on visit_id, so a foreign one would splice two tenants together.
        if (request.visitId() != null) {
            if (appointments.visitBelongsElsewhere(request.visitId(), created.getBusinessId(),
                    request.clientId(), request.clientEmail(), request.clientName(), request.clientPhone())) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown visit");
            }
            created.setVisitId(request.visitId());
        }

        long id = appointments.insertIfSlotFree(created, values(request), LocalDateTime.now(), override);
        created.setId(id);
        if (override != null) {
            applyOverrideTo(created, override);
            auditOverride(created, "POST", "/api/bookings", 201, conflicts, override);
        }

        publishAppointmentUpdate(created);

        // The salon's and the staff member's names were passed as null, so a customer
        // booked in by the salon got a confirmation that never said which salon it was
        // from or who they were seeing.
        String businessName = nameOf("businesses", created.getBusinessId());
        String staffName = created.getStaffId() > 0 ? nameOf("staff", created.getStaffId()) : null;

        // H-01: a visit's earlier services hold their confirmation; the last one sends ONE email
        // for the whole visit. So a visit the hub rolls back halfway never confirmed anything.
        boolean holdConfirmation = request.visitId() != null && Boolean.TRUE.equals(request.visitPending());
        if (!holdConfirmation) afterCommit(() -> bookingNotifications.bookingConfirmed(new BookingNotification(
                created.getId(), request.clientEmail(), created.getClientName(), request.clientPhone(),
                created.getServiceName(), staffName, businessName,
                created.getAppointmentDate(), created.getStartTime(), created.getEndTime(),
                created.getPrice() != null ? created.getPrice() : request.price(),
                created.getPreferredLocale())));

        // Booking someone in ends their wait. Without this they stayed on the list and
        // were emailed "a slot opened" on every later cancellation — for an appointment
        // they already have.
        afterCommitNewTx(() -> waitlist.closeForBooking(
                created.getBusinessId(), request.clientEmail(), created.getServiceId()));
        return created;
    }

    @PutMapping("/{bookingId}")
    @Transactional
    public Appointment updateBooking(@PathVariable("bookingId") String bookingRef,
                                     @jakarta.validation.Valid @RequestBody BookingRequest request,
                                     @RequestHeader(value = "X-User-Id", required = false) String userIdHeader,
                                     @RequestAttribute(name = com.booksy.platform.security.TenantAuthorizationFilter.BOOKING_OVERRIDE_ATTR,
                                             required = false) Boolean canOverride) {
        long bookingId = bookingRefs.resolve(bookingRef);
        Appointment existing = appointments.findById(bookingId);
        if (existing == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Booking not found: " + bookingId);
        }
        // Require date/times — a booking always has them, and toAppointment() would NPE on null.
        validateWindow(request);
        // Same structured conflict check as createBooking. A booking that was already forced
        // through and is saved again at the SAME slot keeps its override instead of asking twice.
        boolean sameSlot = existing.isOverrideApplied()
                && existing.getStaffId() == request.staffId()
                && request.appointmentDate().equals(existing.getAppointmentDate())
                && request.startTime().equals(existing.getStartTime())
                && request.endTime().equals(existing.getEndTime());
        OverrideInfo override = null;
        List<BookingConflict> conflicts = List.of();
        if (sameSlot) {
            override = new OverrideInfo(existing.getOverrideReason(), existing.getOverrideBy(),
                    existing.getOverrideByName(), existing.getOverrideAt());
        } else {
            appointments.lockStaffDay(request.staffId(), request.appointmentDate());   // serialise this staff-day's writes
            conflicts = collectConflicts(request, bookingId);
            BookingOverridePolicy.Outcome outcome = overridePolicy.decide(
                    conflicts, request.override(), Boolean.TRUE.equals(canOverride));
            if (outcome == BookingOverridePolicy.Outcome.OVERRIDDEN) {
                override = overrideInfo(request.override(), userIdHeader);
            }
        }

        Appointment updated = toAppointment(bookingId, request);
        updated.setStatus(existing.getStatus()); // preserve status unless explicitly changed elsewhere
        // #256: an update can never move an appointment to another tenant — the caller
        // proved ownership of THIS row via the path; the body's businessId is ignored.
        updated.setBusinessId(existing.getBusinessId());
        if (request.serviceId() != existing.getServiceId()) {
            ServiceSnapshot snapshot = appointments.serviceSnapshot(updated.getBusinessId(), updated.getServiceId());
            if (snapshot == null) { // #251/#273
                throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
                        "Unknown or inactive service " + request.serviceId() + " for this business");
            }
            updated.setServiceName(snapshot.name());
            updated.setPrice(appointments.staffPrice(updated.getServiceId(), updated.getStaffId(), snapshot.price()));   // FG-W2-02
        } else {
            updated.setServiceName(existing.getServiceName());
            updated.setPrice(existing.getPrice());
        }
        if (request.clientName() != null && !request.clientName().isBlank()) {
            updated.setClientName(request.clientName().trim());
        }

        final long oldStaff = existing.getStaffId();
        final java.time.LocalDate oldDate = existing.getAppointmentDate();
        final java.time.LocalTime oldStart = existing.getStartTime();
        final long oldService = existing.getServiceId();
        final String oldStatus = existing.getStatus();
        appointments.updateIfSlotFree(bookingId, updated, values(request), override);
        // Moved to another time or master: the old time is free, same flow as a cancellation.
        if (!"CANCELLED".equals(oldStatus) && oldDate != null && oldStart != null
                && (oldStaff != updated.getStaffId() || !oldDate.equals(updated.getAppointmentDate())
                        || !oldStart.equals(updated.getStartTime()))) {
            afterCommitNewTx(() -> waitlist.onSlotFreed(existing.getBusinessId(), oldService, oldDate, oldStaff, oldStart));
        }
        if (override != null && !sameSlot) {
            auditOverride(updated, "PUT", "/api/bookings/" + bookingId, 200, conflicts, override);
        }

        // Re-fetch so the response carries every field (clientPhone, paymentStatus, …).
        Appointment refreshed = appointments.findById(bookingId);
        publishAppointmentUpdate(refreshed != null ? refreshed : updated);

        // qa-fix: a salon-side move (drag in the calendar / edit) used to tell the customer
        // nothing, while the customer's own reschedule emails both sides.
        boolean moved = oldDate != null && oldStart != null
                && (!request.appointmentDate().equals(oldDate) || !request.startTime().equals(oldStart)
                        || request.staffId() != oldStaff);
        if (moved && !"CANCELLED".equals(oldStatus) && !"COMPLETED".equals(oldStatus)) {
            String[] contact = appointments.contactDetails(bookingId);
            Appointment after = refreshed != null ? refreshed : updated;
            if (contact != null && contact[0] != null && !contact[0].isBlank()) {
                afterCommit(() -> bookingNotifications.bookingRescheduled(new BookingNotification(
                        bookingId, contact[0], after.getClientName(), contact[1],
                        after.getServiceName(), null, null,
                        after.getAppointmentDate(), after.getStartTime(), after.getEndTime(),
                        after.getPrice(), after.getPreferredLocale())));
            }
        }
        return refreshed != null ? refreshed : updated;
    }

    /** The salon moves a whole multi-service visit (body businessId is checked against every part). */
    @com.booksy.platform.ids.api.IdsOut(com.booksy.platform.ids.api.PublicIdKind.APPOINTMENT)
    @PutMapping("/visit/{visitId}/reschedule")
    public Map<String, Object> rescheduleVisit(@PathVariable java.util.UUID visitId,
            @org.springframework.web.bind.annotation.RequestBody @jakarta.validation.Valid com.booksy.booking.dto.BasketRequests.Move body) {
        if (body.businessId() == null) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.BAD_REQUEST, "businessId is required");
        }
        return customerBookingService.rescheduleVisit(null, body.businessId(), visitId,
                body.appointmentDate(), body.startTime());
    }

    @PutMapping("/{bookingId}/confirm")
    @Transactional
    public Appointment confirmBooking(@PathVariable("bookingId") String bookingRef) {
        long bookingId = bookingRefs.resolve(bookingRef);
        Appointment existing = requireBooking(bookingId);
        BookingStateMachine.assertCanTransition(existing.getStatus(), "CONFIRMED"); // #187
        final boolean wasPending = "PENDING".equalsIgnoreCase(existing.getStatus());
        final String[] contact = wasPending ? appointments.contactDetails(bookingId) : null;
        appointments.markStatus(bookingId, "CONFIRMED");
        existing.setStatus("CONFIRMED");
        publishAppointmentUpdate(existing);
        // Manual confirmation: the customer has been told "waiting for the salon"; now they hear it is confirmed.
        if (wasPending && contact != null && contact[0] != null && !contact[0].isBlank()) {
            afterCommit(() -> bookingNotifications.bookingConfirmed(new BookingNotification(
                    bookingId, contact[0], existing.getClientName(), contact[1], existing.getServiceName(), null, null,
                    existing.getAppointmentDate(), existing.getStartTime(), existing.getEndTime(),
                    existing.getPrice(), existing.getPreferredLocale(), null)));
        }
        return existing;
    }

    /**
     * Mark a PENDING/CONFIRMED booking as COMPLETED without going through the till (business-app "Tamamlandı").
     * Terminal; a booking that already took a payment is completed by the sale itself, so this only moves the status.
     */
    @PutMapping("/{bookingId}/complete")
    @Transactional
    public Appointment completeBooking(@PathVariable("bookingId") String bookingRef) {
        long bookingId = bookingRefs.resolve(bookingRef);
        Appointment existing = requireBooking(bookingId);
        BookingStateMachine.assertCanTransition(existing.getStatus(), "COMPLETED");
        appointments.markStatus(bookingId, "COMPLETED");
        existing.setStatus("COMPLETED");
        publishAppointmentUpdate(existing);
        return existing;
    }

    /**
     * #270: mark a PENDING/CONFIRMED booking as NO_SHOW (client didn't turn up). Terminal.
     *
     * The salon's late-cancellation fee applies. A no-show is the latest possible
     * cancellation — the chair was held and nobody came — so charging for cancelling an
     * hour before and nothing for not turning up at all has the incentive backwards.
     * A salon with no cancellation window has set no policy, and nothing is charged.
     */
    @PutMapping("/{bookingId}/no-show")
    @Transactional
    public Appointment markNoShow(@PathVariable("bookingId") String bookingRef) {
        long bookingId = bookingRefs.resolve(bookingRef);
        Appointment existing = requireBooking(bookingId);
        requireNotPaid(existing, "mark as a no-show");
        // Not before it has started, in the salon's own clock. A booking next week could be
        // marked a no-show — which can carry a fee and counts against the client's
        // eligibility to book again.
        if (existing.getAppointmentDate() != null && existing.getStartTime() != null) {
            if (java.time.LocalDateTime.of(existing.getAppointmentDate(), existing.getStartTime())
                    .isAfter(com.booksy.booking.service.SalonClock.nowAt(jdbc, existing.getBusinessId()))) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "This appointment has not started yet — a no-show can only be recorded once it has.");
            }
        }
        BookingStateMachine.assertCanTransition(existing.getStatus(), "NO_SHOW");
        appointments.markStatus(bookingId, "NO_SHOW");
        existing.setStatus("NO_SHOW");
        if (salonPush != null) {
            try {
                salonPush.notifyTeam(existing.getBusinessId(), existing.getStaffId(), com.booksy.notification.api.SalonPushApi.NO_SHOW, "Müştəri gəlmədi",
                        String.valueOf(existing.getClientName()), java.util.Map.of("bookingId", String.valueOf(bookingId), "route", "/booking/" + bookingId));
            } catch (Exception e) { /* push is best effort */ }
        }

        // Zero hours before start: they are already past it. Only recorded when the salon
        // has a policy, and never over a fee that is already there.
        if (existing.getCancellationFee() == null) {
            try {
                java.math.BigDecimal fee =
                        businessPolicyApi.cancellationFee(existing.getBusinessId(), 0);
                if (fee.signum() > 0) {
                    jdbc.update("UPDATE appointments SET cancellation_fee = ? WHERE id = ?", fee, bookingId);
                    existing.setCancellationFee(fee);
                    // FG-W6-02: collect it the way a customer cancellation does - kept out of the deposit
                    // first, then the saved card, otherwise recorded as owed. Never throws.
                    settleFee(bookingId, existing.getClientEmail(), fee);
                }
            } catch (Exception e) {
                // The no-show itself is the point; a fee that could not be read is a
                // number the salon can still ask for by hand.
                LoggerFactory.getLogger(BookingController.class)
                        .warn("Could not record no-show fee for booking {}: {}", bookingId, e.toString());
            }
        }

        publishAppointmentUpdate(existing);
        return existing;
    }

    /** #153: shared with GET /api/clients/business/{id} — see BusinessClientDirectory. */
    @com.booksy.platform.ids.api.IdsOut(com.booksy.platform.ids.api.PublicIdKind.CLIENT)
    @GetMapping("/business/{businessId}/clients")
    public List<Map<String, Object>> getClientsByBusiness(@PathVariable long businessId,
            @RequestParam(required = false) Integer limit,
            @RequestParam(required = false) Integer offset) {
        return businessClients.listForBusiness(businessId, PageBounds.of(limit, offset)); // #157
    }

    @PutMapping("/{bookingId}/cancel")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Transactional
    public void cancelBooking(@PathVariable("bookingId") String bookingRef,
                              @RequestBody(required = false) Map<String, Object> body) {
        // What the salon typed for the customer. The hub sends it as "reason".
        Object typed = body == null ? null : body.get("note") != null ? body.get("note") : body.get("reason");
        String note = typed == null ? null : String.valueOf(typed);
        long bookingId = bookingRefs.resolve(bookingRef);
        Appointment existing = requireBooking(bookingId);
        requireNotPaid(existing, "cancel");
        BookingStateMachine.assertCanTransition(existing.getStatus(), "CANCELLED"); // #187

        String[] contact = appointments.contactDetails(bookingId); // before the status flip
        final boolean wasPendingRequest = "PENDING".equalsIgnoreCase(existing.getStatus()) && !"PAID".equals(existing.getPaymentStatus());
        existing.setStatus("CANCELLED");
        appointments.markCancelledBySalon(bookingId, note);
        publishAppointmentUpdate(existing);
        // The salon's own cancellation frees the chair too: highlight / notify whoever is waiting for it.
        afterCommitNewTx(() -> waitlist.onSlotFreed(existing.getBusinessId(), existing.getServiceId(),
                existing.getAppointmentDate(), existing.getStaffId(), existing.getStartTime()));

        // FG-W6-02: "charge fee" ticked by the salon (off by default). The salon decided, so the fee is
        // the policy's full late fee; a salon with no policy has nothing to charge.
        if (body != null && Boolean.TRUE.equals(body.get("chargeFee")) && existing.getCancellationFee() == null) {
            try {
                java.math.BigDecimal fee = businessPolicyApi.cancellationFee(existing.getBusinessId(), 0);
                if (fee.signum() > 0) {
                    jdbc.update("UPDATE appointments SET cancellation_fee = ? WHERE id = ?", fee, bookingId);
                    existing.setCancellationFee(fee);
                    settleFee(bookingId, contact[0] != null ? contact[0] : existing.getClientEmail(), fee);
                }
            } catch (Exception e) {
                LoggerFactory.getLogger(BookingController.class)
                        .warn("Could not record cancellation fee for booking {}: {}", bookingId, e.toString());
            }
        }

        // A visit with several services: cancelling the whole visit is one call (so the customer
        // gets one message), cancelling one service leaves the rest standing.
        // FG-W3-01: a package visit is one booking - cancelling any segment cancels all of them.
        boolean wholeVisit = (body != null && Boolean.TRUE.equals(body.get("wholeVisit")))
                || existing.getPackageServiceId() != null;
        java.util.List<java.util.Map<String, Object>> others = existing.getVisitId() == null
                ? java.util.List.of() : appointments.visitSiblings(existing.getVisitId(), bookingId);
        if (wholeVisit) {
            for (java.util.Map<String, Object> o : others) {
                long oid = ((Number) o.get("id")).longValue();
                String st = String.valueOf(o.get("status"));
                if ("CANCELLED".equals(st) || "COMPLETED".equals(st) || "PAID".equals(String.valueOf(o.get("payment_status")))) continue;
                appointments.markCancelledBySalon(oid, note);
                Appointment sib = appointments.findById(oid);
                if (sib != null) { sib.setStatus("CANCELLED"); publishAppointmentUpdate(sib); }
            }
            others = existing.getVisitId() == null ? java.util.List.of() : appointments.visitSiblings(existing.getVisitId(), bookingId);
        }
        final java.util.List<java.util.Map<String, Object>> remaining = others.stream()
                .filter(o -> !"CANCELLED".equals(String.valueOf(o.get("status")))).toList();
        final String said = note == null || note.isBlank() ? null : note.trim();
        if (remaining.isEmpty()) {
            // FG-W3-01: one message for the package, naming it and spanning the whole visit.
            final String shownName = packageDisplayName(existing);
            final java.time.LocalTime shownFrom = existing.getPackageServiceId() == null ? existing.getStartTime()
                    : spanOf(existing, others, true);
            final java.time.LocalTime shownTo = existing.getPackageServiceId() == null ? existing.getEndTime()
                    : spanOf(existing, others, false);
            afterCommit(() -> (wasPendingRequest ? (java.util.function.Consumer<BookingNotification>) bookingNotifications::bookingDeclined
                    : (java.util.function.Consumer<BookingNotification>) bookingNotifications::bookingCancelled).accept(new BookingNotification(
                    bookingId, contact[0], existing.getClientName(), contact[1],
                    shownName, null, null,
                    existing.getAppointmentDate(), shownFrom, shownTo,
                    existing.getPrice(), existing.getPreferredLocale(),
                    // For a cancellation this carries the salon's own words to the customer.
                    said)));
        } else {
            // One service of the visit went; say which, why, and what is still booked.
            java.math.BigDecimal total = remaining.stream()
                    .map(o -> o.get("price") instanceof java.math.BigDecimal b ? b : java.math.BigDecimal.ZERO)
                    .reduce(java.math.BigDecimal.ZERO, java.math.BigDecimal::add);
            afterCommit(() -> bookingNotifications.visitServiceCancelled(new BookingNotification(
                    bookingId, contact[0], existing.getClientName(), contact[1],
                    existing.getServiceName(), null, null,
                    existing.getAppointmentDate(), existing.getStartTime(), existing.getEndTime(),
                    existing.getPrice(), existing.getPreferredLocale(), said,
                    new BookingNotification.VisitChange(
                            existing.getServiceName(),
                            remaining.stream().map(o -> String.valueOf(o.get("service_name"))).toList(),
                            remaining.stream().map(o -> (java.sql.Time) o.get("start_time")).min(java.util.Comparator.naturalOrder()).map(java.sql.Time::toLocalTime).orElse(null),
                            remaining.stream().map(o -> (java.sql.Time) o.get("end_time")).max(java.util.Comparator.naturalOrder()).map(java.sql.Time::toLocalTime).orElse(null),
                            total))));
        }
    }

    /**
     * Recurring booking, step 1: every date's schedule conflicts, before anything is saved.
     * {@code conflicts} is empty for a date that is free.
     */
    @PostMapping("/series-preview")
    public Map<String, Object> previewSeries(@jakarta.validation.Valid @RequestBody SeriesPreviewRequest body) {
        requireFeature("recurring", (long) body.businessId());
        List<Map<String, Object>> rows = new java.util.ArrayList<>();
        for (LocalDate d : body.dates()) {
            BookingRequest r = new BookingRequest(body.businessId(), body.staffId(), null, body.serviceId(), d,
                    body.startTime(), body.endTime(), null, null, null, null, null, null, null, null, null, null, null);
            List<BookingConflict> c = collectConflicts(r, null);
            Map<String, Object> row = new java.util.LinkedHashMap<>();
            row.put("date", d.toString());
            row.put("conflicts", c);
            rows.add(row);
        }
        return Map.of("dates", rows);
    }

    /** Cancel every not-yet-happened occurrence of a series (paid ones are left; refund them first). */
    @PostMapping("/series/{seriesId}/cancel")
    @Transactional
    public Map<String, Object> cancelSeries(@PathVariable java.util.UUID seriesId,
                                            @org.springframework.web.bind.annotation.RequestParam("businessId") long businessId,
                                            @RequestBody(required = false) Map<String, Object> body) {
        Object typed = body == null ? null : body.get("reason");
        String note = typed == null ? null : String.valueOf(typed);
        LocalDateTime now = com.booksy.booking.service.SalonClock.nowAt(jdbc, (int) businessId);
        int cancelled = 0, skipped = 0;
        for (Map<String, Object> o : appointments.remainingInSeries(businessId, seriesId, now.toLocalDate())) {
            long id = ((Number) o.get("id")).longValue();
            String st = String.valueOf(o.get("status"));
            if ("COMPLETED".equals(st) || "PAID".equalsIgnoreCase(String.valueOf(o.get("payment_status")))) { skipped++; continue; }
            Appointment existing = appointments.findById(id);
            if (existing == null) continue;
            String[] contact = appointments.contactDetails(id);
            appointments.markCancelledBySalon(id, note);
            existing.setStatus("CANCELLED");
            publishAppointmentUpdate(existing);
            afterCommitNewTx(() -> waitlist.onSlotFreed(existing.getBusinessId(), existing.getServiceId(),
                    existing.getAppointmentDate(), existing.getStaffId(), existing.getStartTime()));
            if (contact != null && contact[0] != null && !contact[0].isBlank()) {
                final String said = note == null || note.isBlank() ? null : note.trim();
                afterCommit(() -> bookingNotifications.bookingCancelled(new BookingNotification(
                        id, contact[0], existing.getClientName(), contact[1], existing.getServiceName(), null, null,
                        existing.getAppointmentDate(), existing.getStartTime(), existing.getEndTime(),
                        existing.getPrice(), existing.getPreferredLocale(), said)));
            }
            cancelled++;
        }
        return Map.of("cancelled", cancelled, "skipped", skipped);
    }

    /** FG-W3-01: the package's own name for a message about a package visit; the service name otherwise. */
    private String packageDisplayName(Appointment a) {
        if (a.getPackageServiceId() == null) return a.getServiceName();
        try {
            String n = jdbc.queryForObject("SELECT name FROM services WHERE id = ?", String.class, a.getPackageServiceId());
            return n != null ? n : a.getServiceName();
        } catch (Exception e) {
            return a.getServiceName();
        }
    }

    /** FG-W3-01: first start / last end over the clicked segment and its siblings. */
    private static java.time.LocalTime spanOf(Appointment a, List<java.util.Map<String, Object>> siblings, boolean start) {
        java.time.LocalTime best = start ? a.getStartTime() : a.getEndTime();
        for (java.util.Map<String, Object> o : siblings) {
            Object v = o.get(start ? "start_time" : "end_time");
            if (!(v instanceof java.sql.Time t)) continue;
            java.time.LocalTime lt = t.toLocalTime();
            if (best == null || (start ? lt.isBefore(best) : lt.isAfter(best))) best = lt;
        }
        return best;
    }

    /**
     * FG-W3-01: start times at which a package fits for the whole party. Same planner as the
     * customer side; the salon is not held to the minimum notice and sees every hold as busy.
     */
    @GetMapping("/package/slots")
    public Map<String, Object> packageSlots(
            @RequestParam @IdOf(PublicIdKind.BUSINESS) long businessId,
            @RequestParam @IdOf(PublicIdKind.SERVICE) long serviceId,
            @RequestParam LocalDate date,
            @RequestParam(defaultValue = "1") int partySize) {
        com.booksy.booking.service.PackagePlanner.Def def = requirePackage(businessId, serviceId);
        Map<String, Object> out = new java.util.LinkedHashMap<>();
        out.put("date", date.toString());
        out.put("name", def.name());
        out.put("partySize", partySize);
        out.put("maxPartySize", def.maxParty());
        out.put("durationMinutes", def.totalMinutes());
        out.put("availableSlots", packagePlanner.slots(def, date, partySize, null, true));
        out.put("price", com.booksy.booking.service.PackagePlanner.listTotal(def, partySize));
        return out;
    }

    private com.booksy.booking.service.PackagePlanner.Def requirePackage(long businessId, long serviceId) {
        if (packagePlanner == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Not a package");
        return packagePlanner.load(businessId, serviceId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "That service is not a package of this salon"));
    }

    public record PackageBookingRequest(
            @jakarta.validation.constraints.Positive @IdOf(PublicIdKind.BUSINESS) int businessId,
            @jakarta.validation.constraints.Positive @IdOf(PublicIdKind.SERVICE) int serviceId,
            @jakarta.validation.constraints.Min(1) @jakarta.validation.constraints.Max(6) Integer partySize,
            /** One name per person after the first; blank entries are fine. */
            @jakarta.validation.constraints.Size(max = 5) List<@jakarta.validation.constraints.Size(max = 120) String> guestNames,
            @IdOf(PublicIdKind.CLIENT) Integer clientId,
            @jakarta.validation.constraints.Size(max = 255) String clientName,
            @jakarta.validation.constraints.Size(max = 50) String clientPhone,
            @jakarta.validation.constraints.Email String clientEmail,
            @jakarta.validation.constraints.NotNull LocalDate appointmentDate,
            @jakarta.validation.constraints.NotNull LocalTime startTime,
            @jakarta.validation.constraints.Size(max = 2000) String notes,
            OverrideRequest override) {}

    /**
     * FG-W3-01: the salon books a package for a client. Who does which step is decided on the
     * server by the planner, never taken from the request. When the time does not fit, the usual
     * salon override applies: 409 with the conflicts, then {@code override.confirm} from a user who
     * may override forces the staffing (and every segment records the override).
     */
    @PostMapping("/package")
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    public Map<String, Object> createPackageBooking(
            @jakarta.validation.Valid @RequestBody PackageBookingRequest request,
            @RequestHeader(value = "X-User-Id", required = false) String userIdHeader,
            @RequestAttribute(name = com.booksy.platform.security.TenantAuthorizationFilter.BOOKING_OVERRIDE_ATTR,
                    required = false) Boolean canOverride) {
        if (request.partySize() != null && request.partySize() > 1) requireFeature("group_booking", (long) request.businessId());
        com.booksy.booking.service.PackagePlanner.Def def = requirePackage(request.businessId(), request.serviceId());
        int party = request.partySize() == null ? 1 : request.partySize();
        LocalDateTime salonNow = com.booksy.booking.service.SalonClock.nowAt(jdbc, request.businessId());
        if (request.appointmentDate().isBefore(salonNow.toLocalDate())
                || (request.appointmentDate().isEqual(salonNow.toLocalDate())
                        && request.startTime().isBefore(salonNow.toLocalTime()))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Cannot create bookings in the past");
        }
        boolean permitted = Boolean.TRUE.equals(canOverride);
        List<com.booksy.booking.service.PackagePlanner.Segment> segments;
        var plan = packagePlanner.plan(def, request.appointmentDate(), request.startTime(), party, null, true);
        if (plan.isPresent()) {
            segments = plan.get().segments();
        } else {
            segments = packagePlanner.forcedPlan(def, request.startTime(), party)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT,
                            "No specialist can do every step of this package"))
                    .segments();
            List<BookingConflict> conflicts = new java.util.ArrayList<>();
            for (var sg : segments) conflicts.addAll(collectConflicts(packageSegmentRequest(request, sg, null), null));
            if (conflicts.isEmpty()) {
                conflicts.add(BookingConflict.of("DOUBLE_BOOKING",
                        "Not every step of this package can be staffed at that time"));
            }
            overridePolicy.decide(conflicts, request.override(), permitted);   // 409 / 403 unless confirmed
        }

        java.util.UUID visitId = java.util.UUID.randomUUID();
        List<Appointment> items = new java.util.ArrayList<>();
        java.math.BigDecimal total = java.math.BigDecimal.ZERO;
        for (int i = 0; i < segments.size(); i++) {
            var sg = segments.get(i);
            Appointment created = createBooking(packageSegmentRequest(request, sg, visitId), userIdHeader, canOverride);
            String guest = null;
            if (sg.party() > 0 && request.guestNames() != null && request.guestNames().size() >= sg.party()) {
                String g = request.guestNames().get(sg.party() - 1);
                guest = g == null || g.isBlank() ? null : g.trim();
            }
            jdbc.update("UPDATE appointments SET package_service_id = ?, package_step = ?, package_party = ?, "
                    + "package_lead = ?, guest_name = ? WHERE id = ?",
                    (long) request.serviceId(), sg.step(), sg.party(), i == 0, guest, created.getId());
            created.setPackageServiceId((long) request.serviceId());
            created.setPackageStep(sg.step());
            created.setPackageParty(sg.party());
            created.setPackageLead(i == 0);
            created.setGuestName(guest);
            items.add(created);
            if (created.getPrice() != null) total = total.add(created.getPrice());
        }
        // The segments held their confirmations (visitPending); the client gets ONE for the package.
        Appointment lead = items.get(0);
        final java.math.BigDecimal shownTotal = total;
        final java.time.LocalTime from = items.stream().map(Appointment::getStartTime).min(java.util.Comparator.naturalOrder()).orElse(lead.getStartTime());
        final java.time.LocalTime to = items.stream().map(Appointment::getEndTime).max(java.util.Comparator.naturalOrder()).orElse(lead.getEndTime());
        final String businessName = nameOf("businesses", lead.getBusinessId());
        afterCommit(() -> bookingNotifications.bookingConfirmed(new BookingNotification(
                lead.getId(), request.clientEmail(), lead.getClientName(), request.clientPhone(),
                def.name(), null, businessName, lead.getAppointmentDate(), from, to, shownTotal,
                lead.getPreferredLocale())));
        Map<String, Object> resp = new java.util.LinkedHashMap<>();
        resp.put("visitId", visitId.toString());
        resp.put("partySize", party);
        resp.put("price", total);
        resp.put("startTime", from.toString());
        resp.put("endTime", to.toString());
        resp.put("items", items);
        return resp;
    }

    private static BookingRequest packageSegmentRequest(PackageBookingRequest r,
            com.booksy.booking.service.PackagePlanner.Segment sg, java.util.UUID visitId) {
        return new BookingRequest(r.businessId(), (int) sg.staffId(), r.clientId(), (int) sg.serviceId(),
                r.appointmentDate(), sg.start(), sg.end(), r.clientName(), r.clientPhone(), r.clientEmail(),
                null, null, r.notes(), null, r.override(), visitId, visitId != null ? Boolean.TRUE : null, null);
    }

    private void settleFee(long bookingId, String customerEmail, java.math.BigDecimal fee) {
        if (cancellationFees == null) return;
        cancellationFees.settle(bookingId, customerEmail, fee);
    }

    @DeleteMapping("/{bookingId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Transactional
    public void deleteBooking(@PathVariable("bookingId") String bookingRef) {
        long bookingId = bookingRefs.resolve(bookingRef);
        Appointment removed = requireBooking(bookingId);
        appointments.cancelById(bookingId); // #254: soft-delete — the row stays for the audit trail
        removed.setStatus("CANCELLED"); // keep the websocket contract to remove it from realtime UIs
        publishAppointmentUpdate(removed);
    }

    // ── helpers ──────────────────────────────────────────────────────────────

    private Appointment requireBooking(long bookingId) {
        Appointment a = appointments.findById(bookingId);
        if (a == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Booking not found: " + bookingId);
        }
        return a;
    }

    /** All schedule conflicts for a salon-side write; {@code excludeId} is the booking being moved. */
    private List<BookingConflict> collectConflicts(BookingRequest r, Long excludeId) {
        List<BookingConflict> all = new java.util.ArrayList<>(scheduleValidator.collect(
                r.businessId(), r.staffId(), r.appointmentDate(), r.startTime(), r.endTime()));
        BookingConflict notAssigned = scheduleValidator.staffServiceConflict(r.serviceId(), r.staffId());
        if (notAssigned != null) all.add(notAssigned);
        all.addAll(appointments.scheduleClashes(r.staffId(), r.appointmentDate(),
                r.startTime(), r.endTime(), r.serviceId(), excludeId));
        return all;
    }

    private OverrideInfo overrideInfo(OverrideRequest req, String userIdHeader) {
        Long uid = null;
        try {
            if (userIdHeader != null && !userIdHeader.isBlank()) uid = Long.parseLong(userIdHeader.trim());
        } catch (NumberFormatException ignored) { /* leave null */ }
        return new OverrideInfo(BookingOverridePolicy.cleanReason(req), uid,
                appointments.userDisplayName(uid), LocalDateTime.now());
    }

    private static void applyOverrideTo(Appointment a, OverrideInfo o) {
        a.setOverrideApplied(true);
        a.setOverrideReason(o.reason());
        a.setOverrideBy(o.userId());
        a.setOverrideByName(o.userName());
        a.setOverrideAt(o.at());
    }

    private void auditOverride(Appointment a, String method, String path, int status,
                               List<BookingConflict> conflicts, OverrideInfo o) {
        String types = conflicts.stream().map(BookingConflict::type).distinct()
                .reduce((x, y) -> x + "," + y).orElse("");
        audit.record((long) a.getBusinessId(), o.userId(), method, "appointment",
                a.getId() == null ? null : String.valueOf(a.getId()), path, status,
                "Booking override [" + types + "]" + (o.reason() != null ? ": " + o.reason() : ""));
    }

    /** Structured 409: the hub lists the conflicts and, if canOverride, offers "book anyway". */
    @org.springframework.web.bind.annotation.ExceptionHandler(BookingConflictException.class)
    public org.springframework.http.ResponseEntity<Map<String, Object>> onConflicts(BookingConflictException ex) {
        Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("status", 409);
        body.put("error", "Conflict");
        body.put("code", "BOOKING_CONFLICTS");
        body.put("detail", ex.getReason());
        body.put("message", ex.getReason());
        body.put("conflicts", ex.conflicts());
        body.put("canOverride", ex.canOverride());
        return org.springframework.http.ResponseEntity.status(HttpStatus.CONFLICT).body(body);
    }

    private static void validateWindow(BookingRequest r) {
        if (r.appointmentDate() == null || r.startTime() == null || r.endTime() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "appointmentDate, startTime, and endTime are required");
        }
        if (!r.startTime().isBefore(r.endTime())) {
            // #263: the model (LocalDate + LocalTime start/end) has no way to represent a
            // booking that crosses midnight — endTime <= startTime in this domain always
            // means "this would span two calendar days", never a genuine input mistake, so
            // say that plainly instead of the previously generic/confusing message.
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "Overnight bookings that cross midnight are not supported yet — "
                            + "startTime (" + r.startTime() + ") must be before endTime (" + r.endTime()
                            + ") on the same day");
        }
        if (r.clientEmail() != null && !r.clientEmail().isBlank()
                && !r.clientEmail().matches("^[^@]+@[^@]+\\.[^@]+$")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid client email format");
        }
        if (r.clientName() != null && r.clientName().length() > 255) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "clientName exceeds 255 characters");
        }
    }

    private static BookingRequestValues values(BookingRequest r) {
        return new BookingRequestValues(r.clientId(), r.startTime(), r.endTime(), r.price(),
                r.color(), r.notes(), r.clientPhone(), r.clientEmail(), r.idempotencyKey());
    }

    /** Null rather than a failure: a confirmation without a staff name still reads fine. */
    private String nameOf(String table, long id) {
        if (id <= 0) return null;
        try {
            java.util.List<String> names = jdbc.queryForList(
                    "SELECT name FROM " + table + " WHERE id = ?", String.class, id);
            return names.isEmpty() ? null : names.get(0);
        } catch (Exception e) {
            return null;
        }
    }

    private void publishAppointmentUpdate(Appointment appointment) {
        if (appointment == null) return;
        // #125: don't emit realtime/notification side-effects until the DB write commits —
        // a rolled-back transaction must not tell every connected client the booking changed.
        afterCommit(() -> {
            if (appointmentTopics != null) appointmentTopics.publish(appointment);
            else com.booksy.booking.service.AppointmentTopics.legacy(messagingTemplate, appointment);
        });
    }

    /**
     * #125: run {@code action} after the current transaction commits; if no transaction
     * is active (e.g. a read path), run it inline.
     */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private org.springframework.transaction.PlatformTransactionManager txManager;

    /**
     * qa-fix: work that writes (waitlist holds / status) must run in its OWN transaction when it is
     * triggered from afterCommit — a REQUIRED method there joins the already-committed transaction,
     * its writes are never committed, yet the email goes out (offer mailed, no hold, entry still WAITING).
     */
    private void afterCommitNewTx(Runnable action) {
        afterCommit(() -> {
            if (txManager == null) {
                action.run();
                return;
            }
            org.springframework.transaction.support.TransactionTemplate tt =
                    new org.springframework.transaction.support.TransactionTemplate(txManager);
            tt.setPropagationBehavior(org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW);
            tt.executeWithoutResult(status -> action.run());
        });
    }

    private void afterCommit(Runnable action) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    action.run();
                }
            });
        } else {
            action.run();
        }
    }

    private Appointment toAppointment(long id, BookingRequest request) {
        LocalTime safeStart = request.startTime();
        LocalTime safeEnd = request.endTime() != null
                ? request.endTime()
                : (safeStart != null ? safeStart.plusMinutes(30) : LocalTime.of(9, 30));
        Appointment appointment = new Appointment();
        appointment.setId(id);
        appointment.setBusinessId(request.businessId());
        appointment.setStaffId(request.staffId());
        appointment.setClientId(request.clientId() != null ? request.clientId().longValue() : null);
        appointment.setServiceId(request.serviceId());
        appointment.setAppointmentDate(request.appointmentDate());
        appointment.setStartTime(safeStart);
        appointment.setEndTime(safeEnd);
        appointment.setStatus("CONFIRMED");
        return appointment;
    }

    public record BookingRequest(
            @jakarta.validation.constraints.Positive(message = "businessId must be positive") @com.booksy.platform.ids.api.IdOf(com.booksy.platform.ids.api.PublicIdKind.BUSINESS) int businessId,
            @jakarta.validation.constraints.PositiveOrZero @com.booksy.platform.ids.api.IdOf(com.booksy.platform.ids.api.PublicIdKind.STAFF) int staffId, // 0 = unassigned (#156)
            @com.booksy.platform.ids.api.IdOf(com.booksy.platform.ids.api.PublicIdKind.CLIENT) Integer clientId,
            @jakarta.validation.constraints.Positive(message = "serviceId must be positive") @com.booksy.platform.ids.api.IdOf(com.booksy.platform.ids.api.PublicIdKind.SERVICE) int serviceId,
            @jakarta.validation.constraints.NotNull(message = "appointmentDate is required") LocalDate appointmentDate,
            @jakarta.validation.constraints.NotNull(message = "startTime is required") LocalTime startTime,
            LocalTime endTime,
            @jakarta.validation.constraints.Size(max = 255) String clientName,
            @jakarta.validation.constraints.Size(max = 50) String clientPhone,
            @jakarta.validation.constraints.Email String clientEmail,
            @jakarta.validation.constraints.PositiveOrZero BigDecimal price,
            String color,
            @jakarta.validation.constraints.Size(max = 2000) String notes,
            String idempotencyKey,
            // Salon override: {confirm: true, reason?}. Honoured only for a caller with the
            // BOOKING_OVERRIDE permission; ignored when there are no conflicts.
            OverrideRequest override,
            // H-01: the hub books a multi-service visit as one POST per service, all with the
            // same client-generated visitId, so it groups exactly like a web cart (#281).
            java.util.UUID visitId,
            // H-01: more services of this visit follow — hold the customer's confirmation.
            Boolean visitPending,
            // Recurring booking: every occurrence the hub creates carries the same client-generated id.
            java.util.UUID seriesId
    ) {}

    /** Body of {@code POST /api/bookings/series-preview}: one slot, checked on every date. */
    public record SeriesPreviewRequest(
            @jakarta.validation.constraints.Positive @com.booksy.platform.ids.api.IdOf(com.booksy.platform.ids.api.PublicIdKind.BUSINESS) int businessId,
            @jakarta.validation.constraints.PositiveOrZero @com.booksy.platform.ids.api.IdOf(com.booksy.platform.ids.api.PublicIdKind.STAFF) int staffId,
            @jakarta.validation.constraints.Positive @com.booksy.platform.ids.api.IdOf(com.booksy.platform.ids.api.PublicIdKind.SERVICE) int serviceId,
            @jakarta.validation.constraints.NotNull LocalTime startTime,
            @jakarta.validation.constraints.NotNull LocalTime endTime,
            @jakarta.validation.constraints.NotEmpty @jakarta.validation.constraints.Size(max = 52) List<LocalDate> dates
    ) {}

    /**
     * A paid appointment is settled.
     *
     * Cancelling, editing or marking a no-show after the money is taken leaves the till
     * saying one thing and the diary another — and no refund happens as a side effect of
     * a status change, so the client is out of pocket with a cancelled booking. Refund it
     * first; the status follows the money, not the other way round.
     */
    private void requireNotPaid(Appointment booking, String action) {
        String payment = booking.getPaymentStatus() == null ? "" : booking.getPaymentStatus().toUpperCase();
        if ("PAID".equals(payment)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "This appointment is paid for. Refund it before you " + action + " it.");
        }
    }
}
