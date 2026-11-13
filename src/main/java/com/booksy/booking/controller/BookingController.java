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
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.booking.model.Appointment;
import com.booksy.booking.service.BookingAppointmentService;
import com.booksy.booking.service.BookingAppointmentService.BookingRequestValues;
import com.booksy.booking.service.BookingAppointmentService.ServiceSnapshot;
import com.booksy.booking.service.BookingScheduleValidator;
import com.booksy.booking.service.BookingStateMachine;
import com.booksy.booking.service.BusinessClientDirectory;
import com.booksy.notification.api.BookingNotification;
import com.booksy.notification.api.BookingNotificationApi;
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

    private final SimpMessagingTemplate messagingTemplate;
    private final BookingNotificationApi bookingNotifications;
    private final BookingScheduleValidator scheduleValidator;
    private final BusinessClientDirectory businessClients; // #153
    private final BookingAppointmentService appointments;
    private final org.springframework.jdbc.core.JdbcTemplate jdbc;   // salon/staff names for the email
    private final com.booksy.business.api.BusinessPolicyApi businessPolicyApi;
    private final com.booksy.booking.service.WaitlistService waitlist;
    private final com.booksy.booking.api.BookingRefs bookingRefs;

    public BookingController(SimpMessagingTemplate messagingTemplate,
                             BookingNotificationApi bookingNotifications,
                             org.springframework.jdbc.core.JdbcTemplate jdbc,
                             com.booksy.booking.service.WaitlistService waitlist,
                             com.booksy.booking.api.BookingRefs bookingRefs,
                             BookingScheduleValidator scheduleValidator,
                             BusinessClientDirectory businessClients,
                             BookingAppointmentService appointments,
                             com.booksy.business.api.BusinessPolicyApi businessPolicyApi) {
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
            @PathVariable long staffId,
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
            @RequestParam(required = false) Integer staffId,
            @RequestParam(required = false) LocalDate date,
            @RequestParam(required = false) LocalDate startDate,
            @RequestParam(required = false) LocalDate endDate,
            @RequestParam(required = false) Integer limit,
            @RequestParam(required = false) Integer offset) {
        var p = PageBounds.of(limit, offset); // #157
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
    public Appointment createBooking(@jakarta.validation.Valid @RequestBody BookingRequest request) {
        validateWindow(request);
        // Validate appointment date is not in the past
        if (request.appointmentDate().isBefore(LocalDate.now())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Cannot create bookings in the past");
        }
        // #152: also reject a time earlier today (the customer path already does this).
        if (request.appointmentDate().isEqual(LocalDate.now()) && request.startTime().isBefore(LocalTime.now())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Cannot create bookings in the past");
        }
        if (request.notes() != null && request.notes().length() > 2000) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "notes exceeds 2000 characters");
        }
        // #47: enforce business hours / staff working hours / time-off at write time.
        scheduleValidator.validate(request.businessId(), request.staffId(),
                request.appointmentDate(), request.startTime(), request.endTime());
        // #248: the staff member must be assigned to perform this service.
        scheduleValidator.assertStaffPerformsService(request.serviceId(), request.staffId());
        // #150: also enforce the service's before/after buffer.
        appointments.assertNoBufferConflict(request.staffId(), request.appointmentDate(),
                request.startTime(), request.endTime(), request.serviceId(), null);

        // Idempotency: return the existing booking if the same key was already processed.
        if (request.idempotencyKey() != null && !request.idempotencyKey().isBlank()) {
            Appointment prior = appointments.findByIdempotencyKey(request.idempotencyKey());
            if (prior != null) return prior;
        }

        Appointment created = toAppointment(0L, request);
        // #251/#273: the service must exist for this business and be active — a foreign or
        // deactivated serviceId is a 422, never a silent fallback to the client's price.
        ServiceSnapshot snapshot = appointments.serviceSnapshot(created.getBusinessId(), created.getServiceId());
        if (snapshot == null) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "Unknown or inactive service " + request.serviceId() + " for this business");
        }
        created.setServiceName(snapshot.name());
        created.setPrice(snapshot.price());
        if (request.clientName() != null && !request.clientName().isBlank()) {
            created.setClientName(request.clientName().trim());
        }

        long id = appointments.insertIfSlotFree(created, values(request), LocalDateTime.now());
        created.setId(id);

        publishAppointmentUpdate(created);

        // The salon's and the staff member's names were passed as null, so a customer
        // booked in by the salon got a confirmation that never said which salon it was
        // from or who they were seeing.
        String businessName = nameOf("businesses", created.getBusinessId());
        String staffName = created.getStaffId() > 0 ? nameOf("staff", created.getStaffId()) : null;

        afterCommit(() -> bookingNotifications.bookingConfirmed(new BookingNotification(
                created.getId(), request.clientEmail(), created.getClientName(), request.clientPhone(),
                created.getServiceName(), staffName, businessName,
                created.getAppointmentDate(), created.getStartTime(), created.getEndTime(),
                created.getPrice() != null ? created.getPrice() : request.price(),
                created.getPreferredLocale())));

        // Booking someone in ends their wait. Without this they stayed on the list and
        // were emailed "a slot opened" on every later cancellation — for an appointment
        // they already have.
        afterCommit(() -> waitlist.closeForBooking(
                created.getBusinessId(), request.clientEmail(), created.getServiceId()));
        return created;
    }

    @PutMapping("/{bookingId}")
    @Transactional
    public Appointment updateBooking(@PathVariable("bookingId") String bookingRef,
                                     @jakarta.validation.Valid @RequestBody BookingRequest request) {
        long bookingId = bookingRefs.resolve(bookingRef);
        Appointment existing = appointments.findById(bookingId);
        if (existing == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Booking not found: " + bookingId);
        }
        // Require date/times — a booking always has them, and toAppointment() would NPE on null.
        validateWindow(request);
        // #47: same write-time scheduling-rule enforcement as createBooking.
        scheduleValidator.validate(request.businessId(), request.staffId(),
                request.appointmentDate(), request.startTime(), request.endTime());
        // #248: the staff member must be assigned to perform this service.
        scheduleValidator.assertStaffPerformsService(request.serviceId(), request.staffId());
        // #150: buffer check, excluding this appointment so it can move within its own window.
        appointments.assertNoBufferConflict(request.staffId(), request.appointmentDate(),
                request.startTime(), request.endTime(), request.serviceId(), bookingId);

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
            updated.setPrice(snapshot.price());
        } else {
            updated.setServiceName(existing.getServiceName());
            updated.setPrice(existing.getPrice());
        }
        if (request.clientName() != null && !request.clientName().isBlank()) {
            updated.setClientName(request.clientName().trim());
        }

        appointments.updateIfSlotFree(bookingId, updated, values(request));

        // Re-fetch so the response carries every field (clientPhone, paymentStatus, …).
        Appointment refreshed = appointments.findById(bookingId);
        publishAppointmentUpdate(refreshed != null ? refreshed : updated);
        return refreshed != null ? refreshed : updated;
    }

    @PutMapping("/{bookingId}/confirm")
    @Transactional
    public Appointment confirmBooking(@PathVariable("bookingId") String bookingRef) {
        long bookingId = bookingRefs.resolve(bookingRef);
        Appointment existing = requireBooking(bookingId);
        BookingStateMachine.assertCanTransition(existing.getStatus(), "CONFIRMED"); // #187
        appointments.markStatus(bookingId, "CONFIRMED");
        existing.setStatus("CONFIRMED");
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
            String tz = jdbc.query("SELECT timezone FROM businesses WHERE id = ?",
                    rs -> rs.next() ? rs.getString(1) : null, existing.getBusinessId());
            java.time.ZoneId zone;
            try {
                zone = tz == null || tz.isBlank() ? java.time.ZoneId.of("UTC") : java.time.ZoneId.of(tz);
            } catch (Exception e) {
                zone = java.time.ZoneId.of("UTC");
            }
            if (java.time.LocalDateTime.of(existing.getAppointmentDate(), existing.getStartTime())
                    .isAfter(java.time.LocalDateTime.now(zone))) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "This appointment has not started yet — a no-show can only be recorded once it has.");
            }
        }
        BookingStateMachine.assertCanTransition(existing.getStatus(), "NO_SHOW");
        appointments.markStatus(bookingId, "NO_SHOW");
        existing.setStatus("NO_SHOW");

        // Zero hours before start: they are already past it. Only recorded when the salon
        // has a policy, and never over a fee that is already there.
        if (existing.getCancellationFee() == null) {
            try {
                java.math.BigDecimal fee =
                        businessPolicyApi.cancellationFee(existing.getBusinessId(), 0);
                if (fee.signum() > 0) {
                    jdbc.update("UPDATE appointments SET cancellation_fee = ? WHERE id = ?", fee, bookingId);
                    existing.setCancellationFee(fee);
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
    @GetMapping("/business/{businessId}/clients")
    public List<Map<String, Object>> getClientsByBusiness(@PathVariable long businessId,
            @RequestParam(required = false) Integer limit,
            @RequestParam(required = false) Integer offset) {
        return businessClients.listForBusiness(businessId, PageBounds.of(limit, offset)); // #157
    }

    @PutMapping("/{bookingId}/cancel")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Transactional
    public void cancelBooking(@PathVariable("bookingId") String bookingRef) {
        long bookingId = bookingRefs.resolve(bookingRef);
        Appointment existing = requireBooking(bookingId);
        requireNotPaid(existing, "cancel");
        BookingStateMachine.assertCanTransition(existing.getStatus(), "CANCELLED"); // #187

        String[] contact = appointments.contactDetails(bookingId); // before the status flip
        existing.setStatus("CANCELLED");
        appointments.markStatus(bookingId, "CANCELLED");

        publishAppointmentUpdate(existing);
        afterCommit(() -> bookingNotifications.bookingCancelled(new BookingNotification(
                bookingId, contact[0], existing.getClientName(), contact[1],
                existing.getServiceName(), null, null,
                existing.getAppointmentDate(), existing.getStartTime(), existing.getEndTime(),
                existing.getPrice(), existing.getPreferredLocale())));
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
            messagingTemplate.convertAndSend("/topic/appointments/" + appointment.getBusinessId(), appointment);
            messagingTemplate.convertAndSend(
                    "/topic/appointments/" + appointment.getBusinessId() + "/staff/" + appointment.getStaffId(), appointment);
        });
    }

    /**
     * #125: run {@code action} after the current transaction commits; if no transaction
     * is active (e.g. a read path), run it inline.
     */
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
            @jakarta.validation.constraints.Positive(message = "businessId must be positive") int businessId,
            @jakarta.validation.constraints.PositiveOrZero int staffId, // 0 = unassigned (#156)
            Integer clientId,
            @jakarta.validation.constraints.Positive(message = "serviceId must be positive") int serviceId,
            @jakarta.validation.constraints.NotNull(message = "appointmentDate is required") LocalDate appointmentDate,
            @jakarta.validation.constraints.NotNull(message = "startTime is required") LocalTime startTime,
            LocalTime endTime,
            @jakarta.validation.constraints.Size(max = 255) String clientName,
            @jakarta.validation.constraints.Size(max = 50) String clientPhone,
            @jakarta.validation.constraints.Email String clientEmail,
            @jakarta.validation.constraints.PositiveOrZero BigDecimal price,
            String color,
            @jakarta.validation.constraints.Size(max = 2000) String notes,
            String idempotencyKey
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
