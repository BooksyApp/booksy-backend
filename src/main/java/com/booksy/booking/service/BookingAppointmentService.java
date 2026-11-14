package com.booksy.booking.service;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Time;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.dao.IncorrectResultSizeDataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.booking.model.Appointment;

/**
 * #72: the SQL behind {@link com.booksy.booking.controller.BookingController} — reads,
 * the atomic conflict-checked insert/update, and the status/contact helpers. The
 * controller keeps request validation, the DTO→entity mapping and the post-commit
 * websocket/notification side-effects.
 *
 * The insert/update deliberately stay as one atomic {@code WHERE NOT EXISTS ...
 * RETURNING} statement: that, plus the {@code no_overlap_booking} GiST constraint,
 * is what removes the TOCTOU double-book race (#48). #156/#127: an unassigned
 * booking carries {@code staff_id = NULL} and never conflicts.
 */
@Service
public class BookingAppointmentService {

    private static final String APPOINTMENT_SELECT =
        "SELECT id, public_id, business_id, staff_id, COALESCE(client_id, 0) AS client_id, service_id, "
        + "appointment_date, start_time, end_time, status, payment_status, "
        + "service_name, client_name, client_email, client_phone, price, color, notes, "
        // #35: the deposit columns have existed since V41/V71 — without them every
        // read path returned depositAmount=0 / depositPaid=false, so the manager app
        // could never see a requested deposit and admin/customer views disagreed.
        + "deposit_amount, deposit_paid, deposit_requested_at, "
        // What it would have cost without the salon's offer, recorded when the booking was
        // priced. Null on most rows; the calendar badges the ones where it is not.
        + "list_price, "
        // #308: the late-cancellation fee is computed and stored when a customer cancels,
        // and nothing ever read it back — the salon was owed money it could not see.
        + "cancellation_fee, "
        // What the customer chose to pay with, and what was already taken from their gift
        // card at booking (V114). The calendar read neither, so a gift-card booking showed
        // "Paying with: At the salon" and the till asked for the full price.
        + "payment_preference, gift_card_code, promo_code, "
        + "(SELECT COALESCE(SUM(p.amount), 0) FROM appointment_prepayments p "
        + " WHERE p.appointment_id = appointments.id AND p.refunded_at IS NULL "
        + " AND p.settled_sale_id IS NULL) AS prepaid_amount, "
        + "(CASE WHEN points_reserved > 0 AND NOT points_settled AND NOT points_released "
        + " THEN points_value ELSE 0 END) AS points_discount, "
        + "(SELECT SUM(COALESCE(s.total, 0) - COALESCE(s.tip_amount, 0)) FROM sales s "
        + " WHERE s.appointment_id = appointments.id AND s.status = 'COMPLETED') AS paid_amount";

    private final JdbcTemplate jdbc;

    public BookingAppointmentService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record ServiceSnapshot(String name, BigDecimal price) {}

    private final RowMapper<Appointment> rowMapper = new RowMapper<>() {
        @Override
        public Appointment mapRow(ResultSet rs, int rowNum) throws SQLException {
            Appointment a = new Appointment();
            a.setId(rs.getLong("id"));
            a.setPublicId(rs.getObject("public_id", java.util.UUID.class));
            a.setBusinessId(rs.getLong("business_id"));
            a.setStaffId(rs.getLong("staff_id")); // SQL NULL -> 0 == "unassigned"
            a.setClientId(rs.getObject("client_id", Long.class)); // #126: nullable-safe
            a.setServiceId(rs.getLong("service_id"));
            a.setAppointmentDate(rs.getDate("appointment_date").toLocalDate());
            a.setStartTime(rs.getTime("start_time").toLocalTime());
            a.setEndTime(rs.getTime("end_time").toLocalTime());
            a.setStatus(rs.getString("status"));
            a.setPaymentStatus(rs.getString("payment_status"));
            a.setServiceName(rs.getString("service_name"));
            a.setClientName(rs.getString("client_name"));
            a.setClientEmail(rs.getString("client_email"));
            a.setClientPhone(rs.getString("client_phone"));
            a.setPrice(rs.getBigDecimal("price"));
            a.setListPrice(rs.getBigDecimal("list_price"));
            a.setCancellationFee(rs.getBigDecimal("cancellation_fee"));
            a.setColor(rs.getString("color"));
            a.setNotes(rs.getString("notes"));
            // #35: deposit columns (NOT NULL DEFAULT 0/false since V41; requested-at nullable since V71)
            a.setDepositAmount(rs.getBigDecimal("deposit_amount"));
            a.setDepositPaid(rs.getBoolean("deposit_paid"));
            java.sql.Timestamp requestedAt = rs.getTimestamp("deposit_requested_at");
            a.setDepositRequestedAt(requestedAt != null ? requestedAt.toLocalDateTime() : null);
            a.setPaymentPreference(rs.getString("payment_preference"));
            a.setGiftCardCode(rs.getString("gift_card_code"));
            // The till has to show the discount the customer was promised when they booked.
            a.setPromoCode(rs.getString("promo_code"));
            a.setPrepaidAmount(rs.getBigDecimal("prepaid_amount"));
            a.setPointsDiscount(rs.getBigDecimal("points_discount"));
            a.setPaidAmount(rs.getBigDecimal("paid_amount"));
            return a;
        }
    };

    // ── reads ────────────────────────────────────────────────────────────────

    public List<Appointment> listByBusiness(long businessId, LocalDate rangeStart, LocalDate rangeEnd,
                                            int limit, int offset) {
        if (rangeStart != null && rangeEnd != null) {
            return jdbc.query(APPOINTMENT_SELECT + " FROM appointments WHERE business_id = ? AND appointment_date BETWEEN ? AND ? "
                    + "ORDER BY appointment_date ASC, start_time ASC LIMIT ? OFFSET ?",
                    rowMapper, businessId, rangeStart, rangeEnd, limit, offset);
        }
        return jdbc.query(APPOINTMENT_SELECT + " FROM appointments WHERE business_id = ? "
                + "ORDER BY appointment_date ASC, start_time ASC LIMIT ? OFFSET ?",
                rowMapper, businessId, limit, offset);
    }

    public List<Appointment> listByStaff(long staffId, LocalDate rangeStart, LocalDate rangeEnd,
                                         int limit, int offset) {
        if (rangeStart != null && rangeEnd != null) {
            return jdbc.query(APPOINTMENT_SELECT + " FROM appointments WHERE staff_id = ? AND appointment_date BETWEEN ? AND ? "
                    + "ORDER BY appointment_date ASC, start_time ASC LIMIT ? OFFSET ?",
                    rowMapper, staffId, rangeStart, rangeEnd, limit, offset);
        }
        return jdbc.query(APPOINTMENT_SELECT + " FROM appointments WHERE staff_id = ? "
                + "ORDER BY appointment_date ASC, start_time ASC LIMIT ? OFFSET ?",
                rowMapper, staffId, limit, offset);
    }

    public List<Appointment> listFiltered(Integer businessId, Integer staffId,
                                          LocalDate rangeStart, LocalDate rangeEnd, int limit, int offset) {
        StringBuilder sql = new StringBuilder(APPOINTMENT_SELECT + " FROM appointments WHERE 1=1");
        List<Object> params = new ArrayList<>();
        if (businessId != null) { sql.append(" AND business_id = ?"); params.add(businessId); }
        if (staffId != null) { sql.append(" AND staff_id = ?"); params.add(staffId); }
        if (rangeStart != null) { sql.append(" AND appointment_date >= ?"); params.add(rangeStart); }
        if (rangeEnd != null) { sql.append(" AND appointment_date <= ?"); params.add(rangeEnd); }
        sql.append(" ORDER BY appointment_date ASC, start_time ASC LIMIT ? OFFSET ?");
        params.add(limit);
        params.add(offset);
        return jdbc.query(sql.toString(), rowMapper, params.toArray());
    }

    /** By id, or 404. */
    public Appointment getOrThrow(long id) {
        Appointment a = findById(id);
        if (a == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Appointment not found");
        return a;
    }

    /** By id, or {@code null}. */
    public Appointment findById(long id) {
        List<Appointment> m = jdbc.query(APPOINTMENT_SELECT + " FROM appointments WHERE id = ?", rowMapper, id);
        return m.isEmpty() ? null : m.get(0);
    }

    /** An earlier booking recorded under the same idempotency key, or {@code null}. */
    public Appointment findByIdempotencyKey(String key) {
        try {
            return jdbc.queryForObject(APPOINTMENT_SELECT + " FROM appointments WHERE idempotency_key = ?", rowMapper, key);
        } catch (EmptyResultDataAccessException e) {
            return null;
        }
    }

    /** {@code [clientEmail, clientPhone]}, or two nulls if the row is gone. */
    public String[] contactDetails(long id) {
        try {
            return jdbc.queryForObject(
                    "SELECT client_email, client_phone FROM appointments WHERE id = ?",
                    (rs, n) -> new String[] {rs.getString("client_email"), rs.getString("client_phone")}, id);
        } catch (EmptyResultDataAccessException e) {
            return new String[] {null, null};
        }
    }

    /** The catalog name + price for a service in a business, or {@code null}. */
    /** #251/#273: a service only counts if it exists for this business AND is active. */
    public ServiceSnapshot serviceSnapshot(long businessId, long serviceId) {
        try {
            return jdbc.queryForObject(
                    "SELECT name, price FROM services WHERE id = ? AND business_id = ? AND is_active = true "
                    // #277: a service outside its seasonal date window is not bookable.
                    + "AND (available_from IS NULL OR available_from <= CURRENT_DATE) "
                    + "AND (available_to IS NULL OR available_to >= CURRENT_DATE)",
                    (rs, n) -> new ServiceSnapshot(rs.getString("name"), rs.getBigDecimal("price")),
                    serviceId, businessId);
        } catch (IncorrectResultSizeDataAccessException e) {
            // covers EmptyResultDataAccessException (0 rows) and a >1-row result
            return null;
        }
    }

    // ── buffer / padding (#150) ──────────────────────────────────────────────

    /**
     * #150: reject a write whose padded window overlaps another of this staff member's
     * bookings' padded windows — the buffer rule the availability engine applies. The
     * atomic insert/update and the {@code no_overlap_booking} constraint still guard
     * the raw time overlap; this only adds the buffer. No-op with no padding on either
     * side and for unassigned bookings.
     */
    public void assertNoBufferConflict(long staffId, LocalDate date, LocalTime start, LocalTime end,
                                       long newServiceId, Long excludeId) {
        if (staffId <= 0 || date == null || start == null || end == null) return;
        int[] newPad = servicePadding(newServiceId);
        StringBuilder sql = new StringBuilder(
                "SELECT a.start_time, a.end_time, COALESCE(s.padding_before, 0) AS pb, COALESCE(s.padding_after, 0) AS pa "
                + "FROM appointments a LEFT JOIN services s ON s.id = a.service_id "
                + "WHERE a.staff_id = ? AND a.appointment_date = ? AND a.status <> 'CANCELLED'");
        List<Object> args = new ArrayList<>(List.of(staffId, date));
        if (excludeId != null) {
            sql.append(" AND a.id <> ?");
            args.add(excludeId);
        }
        for (Map<String, Object> r : jdbc.queryForList(sql.toString(), args.toArray())) {
            int epb = ((Number) r.get("pb")).intValue();
            int epa = ((Number) r.get("pa")).intValue();
            if (newPad[0] == 0 && newPad[1] == 0 && epb == 0 && epa == 0) {
                continue; // no buffer anywhere — the raw-overlap guards already cover this
            }
            LocalTime es = ((java.sql.Time) r.get("start_time")).toLocalTime();
            LocalTime ee = ((java.sql.Time) r.get("end_time")).toLocalTime();
            if (BookingPadding.bufferOverlaps(start, end, newPad[0], newPad[1], es, ee, epb, epa)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "This time is within another booking's buffer for the selected staff member");
            }
        }
    }

    private int[] servicePadding(long serviceId) {
        try {
            return jdbc.queryForObject(
                    "SELECT COALESCE(padding_before, 0) AS pb, COALESCE(padding_after, 0) AS pa FROM services WHERE id = ?",
                    (rs, n) -> new int[] {rs.getInt("pb"), rs.getInt("pa")}, serviceId);
        } catch (EmptyResultDataAccessException e) {
            return new int[] {0, 0};
        }
    }

    // ── writes ───────────────────────────────────────────────────────────────

    private static final String SLOT_TAKEN = "This time slot is already booked for the selected staff member";

    /**
     * Atomic conflict-check + insert. Returns the new id, or 409s if the slot is taken
     * (either the {@code WHERE NOT EXISTS} matched or the GiST constraint fired).
     */
    public long insertIfSlotFree(Appointment a, BookingRequestValues req, LocalDateTime now) {
        Long staffIdParam = a.getStaffId() > 0 ? a.getStaffId() : null;
        Number id;
        try {
            id = jdbc.queryForObject(
                "INSERT INTO appointments (business_id, staff_id, client_id, service_id, appointment_date, start_time, end_time, "
                + "status, payment_status, created_at, updated_at, service_name, client_name, client_phone, client_email, price, "
                + "color, notes, idempotency_key) "
                + "SELECT ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ? "
                + "WHERE NOT EXISTS ("
                + "  SELECT 1 FROM appointments "
                // #156: an unassigned booking (staff_id IS NULL) is not a real resource.
                + "  WHERE staff_id = ? AND staff_id IS NOT NULL AND appointment_date = ? AND status != 'CANCELLED' "
                + "  AND start_time < ? AND end_time > ?"
                + ") RETURNING id",
                Number.class,
                a.getBusinessId(), staffIdParam, req.clientId(), a.getServiceId(),
                a.getAppointmentDate(), Time.valueOf(a.getStartTime()), Time.valueOf(a.getEndTime()),
                a.getStatus(), "PENDING", Timestamp.valueOf(now), Timestamp.valueOf(now),
                a.getServiceName(), a.getClientName(), req.clientPhone(), req.clientEmail(),
                a.getPrice() != null ? a.getPrice() : req.price(), req.color(), req.notes(), req.idempotencyKey(),
                // WHERE NOT EXISTS parameters (conflict check)
                staffIdParam, a.getAppointmentDate(), req.endTime(), req.startTime());
        } catch (EmptyResultDataAccessException e) {
            // WHERE NOT EXISTS matched → 0 rows inserted → RETURNING produced nothing.
            throw new ResponseStatusException(HttpStatus.CONFLICT, SLOT_TAKEN);
        } catch (DataIntegrityViolationException e) {
            // The EXCLUDE constraint fired (two requests raced the WHERE NOT EXISTS).
            throw new ResponseStatusException(HttpStatus.CONFLICT, SLOT_TAKEN);
        }
        if (id == null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, SLOT_TAKEN);
        }
        // The row got its public_id from the column default; carry it on the entity the caller returns.
        try {
            List<java.util.UUID> pub = jdbc.queryForList(
                    "SELECT public_id FROM appointments WHERE id = ?", java.util.UUID.class, id.longValue());
            if (!pub.isEmpty()) a.setPublicId(pub.get(0));
        } catch (RuntimeException ignored) { /* the booking is saved; the id is looked up on read */ }
        return id.longValue();
    }

    /**
     * Atomic conflict-check + update. 409 if another non-cancelled appointment for this
     * staff overlaps the new window (#48); 404 if the booking is gone.
     */
    public void updateIfSlotFree(long bookingId, Appointment a, BookingRequestValues req) {
        Long staffIdParam = a.getStaffId() > 0 ? a.getStaffId() : null;
        int rows;
        try {
            rows = jdbc.update(
                "UPDATE appointments SET business_id = ?, staff_id = ?, client_id = ?, service_id = ?, appointment_date = ?, "
                + "start_time = ?, end_time = ?, status = ?, updated_at = ?, service_name = ?, client_name = ?, "
                + "client_phone = ?, client_email = ?, price = ?, color = ?, notes = ? "
                + "WHERE id = ? AND NOT EXISTS ("
                + "  SELECT 1 FROM appointments c WHERE c.staff_id = ? AND c.staff_id IS NOT NULL AND c.appointment_date = ? "
                + "  AND c.status != 'CANCELLED' AND c.id != ? AND c.start_time < ? AND c.end_time > ?)",
                a.getBusinessId(), staffIdParam, req.clientId(), a.getServiceId(),
                a.getAppointmentDate(), Time.valueOf(a.getStartTime()), Time.valueOf(a.getEndTime()),
                a.getStatus(), Timestamp.valueOf(LocalDateTime.now()),
                a.getServiceName(), a.getClientName(), req.clientPhone(), req.clientEmail(),
                a.getPrice() != null ? a.getPrice() : req.price(), req.color(), req.notes(),
                bookingId,
                staffIdParam, a.getAppointmentDate(), bookingId,
                Time.valueOf(req.endTime()), Time.valueOf(req.startTime()));
        } catch (DataIntegrityViolationException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, SLOT_TAKEN);
        }
        if (rows == 0) {
            boolean stillExists = Boolean.TRUE.equals(jdbc.queryForObject(
                    "SELECT EXISTS(SELECT 1 FROM appointments WHERE id = ?)", Boolean.class, bookingId));
            throw stillExists
                    ? new ResponseStatusException(HttpStatus.CONFLICT, SLOT_TAKEN)
                    : new ResponseStatusException(HttpStatus.NOT_FOUND, "Booking not found: " + bookingId);
        }
    }

    public void markStatus(long bookingId, String status) {
        jdbc.update("UPDATE appointments SET status = ?, updated_at = ? WHERE id = ?",
                status, Timestamp.valueOf(LocalDateTime.now()), bookingId);
    }

    /** #254: soft-delete — keep the row for the audit trail, just mark it CANCELLED. */
    public void cancelById(long bookingId) {
        jdbc.update("UPDATE appointments SET status = 'CANCELLED', updated_at = NOW() WHERE id = ?", bookingId);
    }

    /**
     * The subset of the request the write statements bind directly (the rest is folded
     * into the {@link Appointment} the controller builds).
     */
    public record BookingRequestValues(Integer clientId, LocalTime startTime, LocalTime endTime,
                                       BigDecimal price, String color, String notes,
                                       String clientPhone, String clientEmail, String idempotencyKey) {}
}
