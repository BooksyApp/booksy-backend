package com.booksy.booking.controller;

import com.booksy.booking.model.Appointment;
import com.booksy.booking.service.BookingScheduleValidator;
import com.booksy.notification.api.BookingNotification;
import com.booksy.notification.api.BookingNotificationApi;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.dao.IncorrectResultSizeDataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Time;
import java.sql.Timestamp;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.List;
import java.util.Map;

@RestController
// Admin/owner booking management. Tenant-owned: every route here is authenticated
// and ownership-checked by TenantAuthorizationFilter via the /api/bookings mapping.
//
// The legacy /api/public/bookings alias (a gateway-era RewritePath) was removed: the
// /api/public/ prefix is treated as unauthenticated by PublicRoutes/EdgeAuthenticationFilter,
// which exposed this whole controller — list/read/update/confirm/cancel/delete of any
// business's appointments — anonymously (#36). Customer-facing booking flows have their
// own tenant-exempt home at /api/customer/bookings (CustomerBookingController).
@RequestMapping("/api/bookings")
public class BookingController {
    private final SimpMessagingTemplate messagingTemplate;
    private final JdbcTemplate jdbcTemplate;
    private final BookingNotificationApi bookingNotifications;
    private final BookingScheduleValidator scheduleValidator;
    private static final String APPOINTMENT_SELECT =
        "SELECT id, business_id, staff_id, COALESCE(client_id, 0) AS client_id, service_id, " +
        "appointment_date, start_time, end_time, status, payment_status, " +
        "service_name, client_name, client_email, client_phone, price, color, notes";

    private final RowMapper<Appointment> appointmentRowMapper = new RowMapper<>() {
        @Override
        public Appointment mapRow(ResultSet rs, int rowNum) throws SQLException {
            Appointment appointment = new Appointment();
            appointment.setId(rs.getLong("id"));
            appointment.setBusinessId(rs.getInt("business_id"));
            appointment.setStaffId(rs.getInt("staff_id"));
            appointment.setClientId(rs.getObject("client_id", Integer.class)); // #126: nullable-safe
            appointment.setServiceId(rs.getInt("service_id"));
            appointment.setAppointmentDate(rs.getDate("appointment_date").toLocalDate());
            appointment.setStartTime(rs.getTime("start_time").toLocalTime());
            appointment.setEndTime(rs.getTime("end_time").toLocalTime());
            appointment.setStatus(rs.getString("status"));
            appointment.setPaymentStatus(rs.getString("payment_status"));
            appointment.setServiceName(rs.getString("service_name"));
            appointment.setClientName(rs.getString("client_name"));
            appointment.setClientEmail(rs.getString("client_email"));
            appointment.setClientPhone(rs.getString("client_phone"));
            appointment.setPrice(rs.getBigDecimal("price"));
            appointment.setColor(rs.getString("color"));
            appointment.setNotes(rs.getString("notes"));
            return appointment;
        }
    };

    public BookingController(SimpMessagingTemplate messagingTemplate, JdbcTemplate jdbcTemplate,
                             BookingNotificationApi bookingNotifications,
                             BookingScheduleValidator scheduleValidator) {
        this.messagingTemplate = messagingTemplate;
        this.jdbcTemplate = jdbcTemplate;
        this.bookingNotifications = bookingNotifications;
        this.scheduleValidator = scheduleValidator;
    }

    @GetMapping("/business/{businessId}")
    public List<Appointment> getBookingsByBusiness(
            @PathVariable int businessId,
            @RequestParam(required = false) LocalDate date,
            @RequestParam(required = false) LocalDate startDate,
            @RequestParam(required = false) LocalDate endDate) {
        LocalDate rangeStart = date != null ? date : startDate;
        LocalDate rangeEnd = date != null ? date : endDate;
        if (rangeStart != null && rangeEnd != null) {
            return jdbcTemplate.query(
                    APPOINTMENT_SELECT + " FROM appointments WHERE business_id = ? AND appointment_date BETWEEN ? AND ? ORDER BY appointment_date ASC, start_time ASC",
                    appointmentRowMapper, businessId, rangeStart, rangeEnd
            );
        }
        return jdbcTemplate.query(
                APPOINTMENT_SELECT + " FROM appointments WHERE business_id = ? ORDER BY appointment_date ASC, start_time ASC",
                appointmentRowMapper, businessId
        );
    }

    @GetMapping("/staff/{staffId}")
    public List<Appointment> getBookingsByStaff(
            @PathVariable int staffId,
            @RequestParam(required = false) LocalDate date,
            @RequestParam(required = false) LocalDate startDate,
            @RequestParam(required = false) LocalDate endDate) {
        LocalDate rangeStart = date != null ? date : startDate;
        LocalDate rangeEnd = date != null ? date : endDate;
        if (rangeStart != null && rangeEnd != null) {
            return jdbcTemplate.query(
                    APPOINTMENT_SELECT + " FROM appointments WHERE staff_id = ? AND appointment_date BETWEEN ? AND ? ORDER BY appointment_date ASC, start_time ASC",
                    appointmentRowMapper, staffId, rangeStart, rangeEnd
            );
        }
        return jdbcTemplate.query(
                APPOINTMENT_SELECT + " FROM appointments WHERE staff_id = ? ORDER BY appointment_date ASC, start_time ASC",
                appointmentRowMapper, staffId
        );
    }

    @GetMapping
    public List<Appointment> getAllBookings(
            @RequestParam(required = true) Integer businessId,
            @RequestParam(required = false) Integer staffId,
            @RequestParam(required = false) LocalDate date,
            @RequestParam(required = false) LocalDate startDate,
            @RequestParam(required = false) LocalDate endDate) {
        StringBuilder sql = new StringBuilder(APPOINTMENT_SELECT + " FROM appointments WHERE 1=1");
        java.util.List<Object> params = new java.util.ArrayList<>();
        LocalDate rangeStart = date != null ? date : startDate;
        LocalDate rangeEnd = date != null ? date : endDate;

        if (businessId != null) {
            sql.append(" AND business_id = ?");
            params.add(businessId);
        }
        if (staffId != null) {
            sql.append(" AND staff_id = ?");
            params.add(staffId);
        }
        if (rangeStart != null) {
            sql.append(" AND appointment_date >= ?");
            params.add(rangeStart);
        }
        if (rangeEnd != null) {
            sql.append(" AND appointment_date <= ?");
            params.add(rangeEnd);
        }
        sql.append(" ORDER BY appointment_date ASC, start_time ASC");
        return jdbcTemplate.query(sql.toString(), appointmentRowMapper, params.toArray());
    }

    // Fetch a single appointment by id. The admin calendar's detail view calls
    // GET /api/appointments/{id} (rewritten to /api/bookings/{id}); without this
    // handler the request had no mapping and surfaced as a 500. Tenant ownership
    // is already enforced by TenantAuthorizationFilter for this path.
    @GetMapping("/{bookingId}")
    public Appointment getBookingById(@PathVariable long bookingId) {
        try {
            return jdbcTemplate.queryForObject(
                    APPOINTMENT_SELECT + " FROM appointments WHERE id = ?",
                    appointmentRowMapper, bookingId);
        } catch (EmptyResultDataAccessException e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Appointment not found");
        }
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    public Appointment createBooking(@RequestBody BookingRequest request) {
        if (request.appointmentDate() == null || request.startTime() == null || request.endTime() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "appointmentDate, startTime, and endTime are required");
        }
        // Validate time order
        if (request.startTime() != null && request.endTime() != null
                && !request.startTime().isBefore(request.endTime())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "startTime must be before endTime");
        }
        // Validate appointment date is not in the past
        if (request.appointmentDate() != null && request.appointmentDate().isBefore(LocalDate.now())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Cannot create bookings in the past");
        }
        // #152: also reject a time earlier today (the customer path already does this).
        if (request.appointmentDate() != null && request.appointmentDate().isEqual(LocalDate.now())
                && request.startTime() != null && request.startTime().isBefore(LocalTime.now())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Cannot create bookings in the past");
        }
        // Validate email format
        if (request.clientEmail() != null && !request.clientEmail().isBlank()
                && !request.clientEmail().matches("^[^@]+@[^@]+\\.[^@]+$")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid client email format");
        }
        // Validate field lengths
        if (request.clientName() != null && request.clientName().length() > 255) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "clientName exceeds 255 characters");
        }
        if (request.notes() != null && request.notes().length() > 2000) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "notes exceeds 2000 characters");
        }
        // #47: enforce business hours / staff working hours / time-off at write time,
        // not just past-date + overlap.
        scheduleValidator.validate(request.businessId(), request.staffId(),
                request.appointmentDate(), request.startTime(), request.endTime());

        // Idempotency: return existing booking if same key was already processed
        if (request.idempotencyKey() != null && !request.idempotencyKey().isBlank()) {
            try {
                Appointment existing = jdbcTemplate.queryForObject(
                    APPOINTMENT_SELECT + " FROM appointments WHERE idempotency_key = ?",
                    appointmentRowMapper, request.idempotencyKey());
                if (existing != null) return existing;
            } catch (EmptyResultDataAccessException ignored) {}
        }
        // Atomic conflict check + insert using a single SQL statement.
        // The WHERE NOT EXISTS clause and the INSERT are executed atomically by PostgreSQL,
        // eliminating the TOCTOU race condition that existed with the old SELECT COUNT → INSERT pattern.
        // V1's no_overlap_booking EXCLUDE USING gist constraint is the final safety net
        // in case concurrent requests slip through (e.g. via direct DB access or bugs).
        // Both it and this check ignore staff_id = 0 (unassigned) — see #156 / V8.
        Appointment created = toAppointment(0L, request);
        ServiceSnapshot serviceSnapshot = fetchServiceSnapshot(created.getBusinessId(), created.getServiceId());
        if (serviceSnapshot != null) {
            created.setServiceName(serviceSnapshot.name());
            created.setPrice(serviceSnapshot.price());
        }
        if (request.clientName() != null && !request.clientName().isBlank()) {
            created.setClientName(request.clientName().trim());
        }
        LocalDateTime now = LocalDateTime.now();
        Number generatedId;
        try {
            generatedId = jdbcTemplate.queryForObject(
                "INSERT INTO appointments (business_id, staff_id, client_id, service_id, appointment_date, start_time, end_time, status, payment_status, created_at, updated_at, service_name, client_name, client_phone, client_email, price, color, notes, idempotency_key) " +
                "SELECT ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ? " +
                "WHERE NOT EXISTS (" +
                "  SELECT 1 FROM appointments " +
                // #156: staff_id = 0 means "unassigned" — such bookings are not a
                // real resource and must not conflict with each other.
                "  WHERE staff_id = ? AND staff_id <> 0 AND appointment_date = ? AND status != 'CANCELLED' " +
                "  AND start_time < ? AND end_time > ?" +
                ") RETURNING id",
                Number.class,
                created.getBusinessId(),
                created.getStaffId(),
                request.clientId(),
                created.getServiceId(),
                created.getAppointmentDate(),
                Time.valueOf(created.getStartTime()),
                Time.valueOf(created.getEndTime()),
                created.getStatus(),
                "PENDING",
                Timestamp.valueOf(now),
                Timestamp.valueOf(now),
                created.getServiceName(),
                created.getClientName(),
                request.clientPhone(),
                request.clientEmail(),
                created.getPrice() != null ? created.getPrice() : request.price(),
                request.color(),
                request.notes(),
                request.idempotencyKey(),
                // WHERE NOT EXISTS parameters (conflict check)
                request.staffId(),
                request.appointmentDate(),
                request.endTime(),
                request.startTime()
            );
        } catch (EmptyResultDataAccessException e) {
            // The WHERE NOT EXISTS conflict check matched, so the INSERT wrote 0
            // rows and RETURNING id produced no result. queryForObject signals that
            // by throwing here (it never returns null), so this is the normal
            // "slot already taken" path — map it to 409, not 500.
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                "This time slot is already booked for the selected staff member");
        } catch (org.springframework.dao.DataIntegrityViolationException e) {
            // Catches the EXCLUDE constraint violation (23P01) if two requests
            // slip through the WHERE NOT EXISTS check simultaneously
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                "This time slot is already booked for the selected staff member");
        }
        if (generatedId == null) {
            // Defensive: queryForObject throws rather than returning null, but keep
            // this as a safety net in case the JDBC driver ever returns null.
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                "This time slot is already booked for the selected staff member");
        }
        if (generatedId != null) {
            created.setId(generatedId.longValue());
        }
        publishAppointmentUpdate(created);
        afterCommit(() -> bookingNotifications.bookingConfirmed(new BookingNotification(
                created.getId(),
                request.clientEmail(),
                created.getClientName(),
                request.clientPhone(),
                created.getServiceName(),
                null,
                null,
                created.getAppointmentDate(),
                created.getStartTime(),
                created.getEndTime(),
                created.getPrice() != null ? created.getPrice() : request.price()
        )));
        return created;
    }

    @PutMapping("/{bookingId}")
    @Transactional
    public Appointment updateBooking(@PathVariable long bookingId, @RequestBody BookingRequest request) {
        // Fetch existing to preserve status and check it exists
        Appointment existing = findById(bookingId);
        if (existing == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Booking not found: " + bookingId);
        }
        // Require date/times — a booking always has them, and toAppointment()/Time.valueOf
        // would NPE (500) on null. Mirrors createBooking's required-field check.
        if (request.appointmentDate() == null || request.startTime() == null || request.endTime() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "appointmentDate, startTime, and endTime are required");
        }
        // Validate time order
        if (request.startTime() != null && request.endTime() != null
                && !request.startTime().isBefore(request.endTime())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "startTime must be before endTime");
        }
        // Validate email format
        if (request.clientEmail() != null && !request.clientEmail().isBlank()
                && !request.clientEmail().matches("^[^@]+@[^@]+\\.[^@]+$")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid client email format");
        }
        // #47: same write-time scheduling-rule enforcement as createBooking.
        scheduleValidator.validate(request.businessId(), request.staffId(),
                request.appointmentDate(), request.startTime(), request.endTime());

        Appointment updated = toAppointment(bookingId, request);
        // Preserve the existing status unless explicitly provided in the request
        updated.setStatus(existing.getStatus());
        // Only update service snapshot if the service changed
        if (request.serviceId() != existing.getServiceId()) {
            ServiceSnapshot serviceSnapshot = fetchServiceSnapshot(updated.getBusinessId(), updated.getServiceId());
            if (serviceSnapshot != null) {
                updated.setServiceName(serviceSnapshot.name());
                updated.setPrice(serviceSnapshot.price());
            }
        } else {
            // Preserve the original booked price and service name
            updated.setServiceName(existing.getServiceName());
            updated.setPrice(existing.getPrice());
        }
        if (request.clientName() != null && !request.clientName().isBlank()) {
            updated.setClientName(request.clientName().trim());
        }
        // Atomic conflict check: the UPDATE only applies if no OTHER non-cancelled
        // appointment for this staff overlaps the new window (#48 — replaces the old
        // non-atomic SELECT COUNT then UPDATE, which had a TOCTOU double-book race).
        int rows;
        try {
            rows = jdbcTemplate.update(
                "UPDATE appointments SET business_id = ?, staff_id = ?, client_id = ?, service_id = ?, appointment_date = ?, start_time = ?, end_time = ?, status = ?, updated_at = ?, service_name = ?, client_name = ?, client_phone = ?, client_email = ?, price = ?, color = ?, notes = ? " +
                "WHERE id = ? AND NOT EXISTS (" +
                "  SELECT 1 FROM appointments c WHERE c.staff_id = ? AND c.appointment_date = ? " +
                "  AND c.status != 'CANCELLED' AND c.id != ? AND c.start_time < ? AND c.end_time > ?)",
                updated.getBusinessId(),
                updated.getStaffId(),
                request.clientId(),
                updated.getServiceId(),
                updated.getAppointmentDate(),
                Time.valueOf(updated.getStartTime()),
                Time.valueOf(updated.getEndTime()),
                updated.getStatus(),
                Timestamp.valueOf(LocalDateTime.now()),
                updated.getServiceName(),
                updated.getClientName(),
                request.clientPhone(),
                request.clientEmail(),
                updated.getPrice() != null ? updated.getPrice() : request.price(),
                request.color(),
                request.notes(),
                bookingId,
                request.staffId(), request.appointmentDate(), bookingId,
                Time.valueOf(request.endTime()), Time.valueOf(request.startTime())
            );
        } catch (org.springframework.dao.DataIntegrityViolationException e) {
            // The V1 EXCLUDE-USING-gist constraint fired on a racing update.
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                "This time slot is already booked for the selected staff member");
        }
        if (rows == 0) {
            // Either the booking is gone, or the NOT EXISTS conflict check matched.
            boolean stillExists = Boolean.TRUE.equals(jdbcTemplate.queryForObject(
                    "SELECT EXISTS(SELECT 1 FROM appointments WHERE id = ?)", Boolean.class, bookingId));
            throw stillExists
                ? new ResponseStatusException(HttpStatus.CONFLICT, "This time slot is already booked for the selected staff member")
                : new ResponseStatusException(HttpStatus.NOT_FOUND, "Booking not found: " + bookingId);
        }
        // Re-fetch the full row so the response includes all fields (clientPhone, paymentStatus, etc.)
        Appointment refreshed = findById(bookingId);
        publishAppointmentUpdate(refreshed != null ? refreshed : updated);
        return refreshed != null ? refreshed : updated;
    }

    @PutMapping("/{bookingId}/confirm")
    @Transactional
    public Appointment confirmBooking(@PathVariable long bookingId) {
        Appointment existing = findById(bookingId);
        if (existing == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Booking not found: " + bookingId);
        }
        jdbcTemplate.update(
                "UPDATE appointments SET status = ?, updated_at = ? WHERE id = ?",
                "CONFIRMED",
                Timestamp.valueOf(LocalDateTime.now()),
                bookingId
        );
        existing.setStatus("CONFIRMED");
        publishAppointmentUpdate(existing);
        return existing;
    }

    @GetMapping("/business/{businessId}/clients")
    public List<Map<String, Object>> getClientsByBusiness(@PathVariable int businessId) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT DISTINCT ON (LOWER(COALESCE(client_name, '')), COALESCE(client_phone, ''), COALESCE(client_email, '')) " +
                "COALESCE(client_id, 0) AS client_id, client_name, client_phone, client_email, business_id, " +
                "COUNT(*) OVER (PARTITION BY LOWER(COALESCE(client_name, ''))) AS total_visits, " +
                "SUM(price) OVER (PARTITION BY LOWER(COALESCE(client_name, ''))) AS total_spent, " +
                "MAX(appointment_date) OVER (PARTITION BY LOWER(COALESCE(client_name, ''))) AS last_visit_date, " +
                "SUM(CASE WHEN status = 'PENDING' THEN 1 ELSE 0 END) OVER (PARTITION BY LOWER(COALESCE(client_name, ''))) AS pending_appointments, " +
                "SUM(CASE WHEN status = 'CONFIRMED' THEN 1 ELSE 0 END) OVER (PARTITION BY LOWER(COALESCE(client_name, ''))) AS confirmed_appointments, " +
                "SUM(CASE WHEN status = 'COMPLETED' THEN 1 ELSE 0 END) OVER (PARTITION BY LOWER(COALESCE(client_name, ''))) AS completed_appointments, " +
                "SUM(CASE WHEN status = 'CANCELLED' THEN 1 ELSE 0 END) OVER (PARTITION BY LOWER(COALESCE(client_name, ''))) AS cancelled_appointments " +
                "FROM appointments WHERE business_id = ? AND client_name IS NOT NULL " +
                "ORDER BY LOWER(COALESCE(client_name, '')), COALESCE(client_phone, ''), COALESCE(client_email, ''), appointment_date DESC",
                businessId
        );
        // Map to camelCase ClientWithStats structure expected by the frontend
        List<Map<String, Object>> result = new java.util.ArrayList<>();
        for (Map<String, Object> row : rows) {
            Map<String, Object> dto = new java.util.LinkedHashMap<>();
            Object rawName = row.get("client_name");
            String fullName = rawName != null ? rawName.toString().trim() : "";
            String[] parts = fullName.split("\\s+", 2);
            dto.put("id", row.getOrDefault("client_id", 0));
            dto.put("businessId", row.getOrDefault("business_id", businessId));
            dto.put("firstName", parts.length > 0 ? parts[0] : fullName);
            dto.put("lastName", parts.length > 1 ? parts[1] : null);
            dto.put("email", row.get("client_email"));
            dto.put("phone", row.get("client_phone"));
            dto.put("birthday", null);
            dto.put("gender", null);
            dto.put("address", null);
            dto.put("city", null);
            dto.put("state", null);
            dto.put("zipCode", null);
            dto.put("country", null);
            dto.put("notes", null);
            dto.put("avatarUrl", null);
            dto.put("preferredLanguage", null);
            dto.put("preferredContactMethod", null);
            dto.put("status", "ACTIVE");
            dto.put("allowMarketingEmails", null);
            dto.put("allowSmsNotifications", null);
            dto.put("createdAt", null);
            dto.put("updatedAt", null);
            dto.put("totalVisits", row.getOrDefault("total_visits", 0));
            dto.put("totalSpent", row.getOrDefault("total_spent", null));
            Object lastVisit = row.get("last_visit_date");
            dto.put("lastVisitDate", lastVisit != null ? lastVisit.toString() : null);
            dto.put("pendingAppointments", row.getOrDefault("pending_appointments", 0));
            dto.put("confirmedAppointments", row.getOrDefault("confirmed_appointments", 0));
            dto.put("completedAppointments", row.getOrDefault("completed_appointments", 0));
            dto.put("cancelledAppointments", row.getOrDefault("cancelled_appointments", 0));
            result.add(dto);
        }
        return result;
    }

    @PutMapping("/{bookingId}/cancel")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Transactional
    public void cancelBooking(@PathVariable long bookingId) {
        Appointment existing = findById(bookingId);
        if (existing == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Booking not found: " + bookingId);
        }
        // Fetch contact details before updating status
        String[] contactDetails = fetchContactDetails(bookingId);
        String clientEmail = contactDetails[0];
        String clientPhone = contactDetails[1];

        existing.setStatus("CANCELLED");
        jdbcTemplate.update(
                "UPDATE appointments SET status = ?, updated_at = ? WHERE id = ?",
                "CANCELLED",
                Timestamp.valueOf(LocalDateTime.now()),
                bookingId
        );
        publishAppointmentUpdate(existing);
        afterCommit(() -> bookingNotifications.bookingCancelled(new BookingNotification(
                bookingId,
                clientEmail,
                existing.getClientName(),
                clientPhone,
                existing.getServiceName(),
                null,
                null,
                existing.getAppointmentDate(),
                existing.getStartTime(),
                existing.getEndTime(),
                existing.getPrice()
        )));
    }

    @DeleteMapping("/{bookingId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Transactional
    public void deleteBooking(@PathVariable long bookingId) {
        Appointment removed = findById(bookingId);
        if (removed == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Booking not found: " + bookingId);
        }
        jdbcTemplate.update("DELETE FROM appointments WHERE id = ?", bookingId);
        removed.setStatus("CANCELLED"); // Keep websocket contract to remove from realtime UIs.
        publishAppointmentUpdate(removed);
    }

    private String[] fetchContactDetails(long bookingId) {
        try {
            return jdbcTemplate.queryForObject(
                    "SELECT client_email, client_phone FROM appointments WHERE id = ?",
                    (rs, rowNum) -> new String[]{rs.getString("client_email"), rs.getString("client_phone")},
                    bookingId
            );
        } catch (EmptyResultDataAccessException e) {
            return new String[]{null, null};
        }
    }

    private Appointment findById(long bookingId) {
        List<Appointment> matches = jdbcTemplate.query(
                APPOINTMENT_SELECT + " FROM appointments WHERE id = ?",
                appointmentRowMapper, bookingId
        );
        return matches.isEmpty() ? null : matches.get(0);
    }

    private ServiceSnapshot fetchServiceSnapshot(int businessId, int serviceId) {
        try {
            return jdbcTemplate.queryForObject(
                    "SELECT name, price FROM services WHERE id = ? AND business_id = ?",
                    (rs, rowNum) -> new ServiceSnapshot(rs.getString("name"), rs.getBigDecimal("price")),
                    serviceId,
                    businessId
            );
        } catch (EmptyResultDataAccessException e) {
            return null;
        } catch (IncorrectResultSizeDataAccessException e) {
            return null;
        }
    }

    private void publishAppointmentUpdate(Appointment appointment) {
        if (appointment == null) return;
        // #125: don't emit realtime/notification side-effects until the DB write commits —
        // a rolled-back transaction must not tell every connected client the booking changed.
        afterCommit(() -> {
            messagingTemplate.convertAndSend("/topic/appointments/" + appointment.getBusinessId(), appointment);
            messagingTemplate.convertAndSend("/topic/appointments/" + appointment.getBusinessId() + "/staff/" + appointment.getStaffId(), appointment);
        });
    }

    /**
     * #125: run {@code action} after the current transaction commits; if no transaction
     * is active (e.g. a read path), run it inline. Keeps WebSocket + notification
     * side-effects from firing on a flow that ends up rolling back.
     */
    private void afterCommit(Runnable action) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCommit() { action.run(); }
            });
        } else {
            action.run();
        }
    }

    private Appointment toAppointment(long id, BookingRequest request) {
        LocalDate safeDate = request.appointmentDate();
        LocalTime safeStart = request.startTime();
        LocalTime safeEnd = request.endTime() != null ? request.endTime() : (safeStart != null ? safeStart.plusMinutes(30) : LocalTime.of(9, 30));
        Appointment appointment = new Appointment();
        appointment.setId(id);
        appointment.setBusinessId(request.businessId());
        appointment.setStaffId(request.staffId());
        appointment.setClientId(request.clientId() != null ? request.clientId() : 0);
        appointment.setServiceId(request.serviceId());
        appointment.setAppointmentDate(safeDate);
        appointment.setStartTime(safeStart);
        appointment.setEndTime(safeEnd);
        appointment.setStatus("CONFIRMED");
        return appointment;
    }

    public record BookingRequest(
            int businessId,
            int staffId,
            Integer clientId,
            int serviceId,
            LocalDate appointmentDate,
            LocalTime startTime,
            LocalTime endTime,
            String clientName,
            String clientPhone,
            String clientEmail,
            BigDecimal price,
            String color,
            String notes,
            String idempotencyKey   // ADD THIS
    ) {}

    private record ServiceSnapshot(String name, BigDecimal price) {}
}
