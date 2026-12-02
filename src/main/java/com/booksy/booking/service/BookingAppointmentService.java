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

import com.booksy.booking.dto.BookingConflict;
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
        + "client_address, travel_fee, "
        // FG-W4-01: the client has an allergy note or a patch-test date (calendar warning icon).
        + "(EXISTS (SELECT 1 FROM client_notes cn WHERE cn.client_id = appointments.client_id AND cn.kind = 'ALLERGY') "
        + "OR EXISTS (SELECT 1 FROM clients cl WHERE cl.id = appointments.client_id AND cl.patch_test_date IS NOT NULL)) AS client_alert, "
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
        + "override_applied, override_reason, override_by, override_by_name, override_at, "
        + "payment_preference, gift_card_code, promo_code, visit_id, series_id, package_service_id, package_step, package_party, package_lead, guest_name, client_answers, cancelled_by, cancellation_note, late_minutes, late_noted_at, "
        + "(SELECT COALESCE(SUM(p.amount), 0) FROM appointment_prepayments p "
        + " WHERE p.appointment_id = appointments.id AND p.refunded_at IS NULL "
        + " AND p.settled_sale_id IS NULL) AS prepaid_amount, "
        + "(CASE WHEN points_reserved > 0 AND NOT points_settled AND NOT points_released "
        + " THEN points_value ELSE 0 END) AS points_discount, "
        + "(SELECT SUM(COALESCE(s.total, 0) - COALESCE(s.tip_amount, 0)) FROM sales s "
        + " WHERE s.appointment_id = appointments.id AND s.status = 'COMPLETED') AS paid_amount, "
        // FROM / RANGE: the stored price is the minimum until the till sets the final one, so the
        // calendar can say "from 30" / "30-50". A paid visit's price is final: FIXED.
        + "(CASE WHEN payment_status = 'PAID' THEN 'FIXED' ELSE (SELECT sv.price_type FROM services sv "
        + " WHERE sv.id = appointments.service_id) END) AS price_type, "
        + "(CASE WHEN payment_status = 'PAID' THEN NULL ELSE (SELECT CASE WHEN sv.price_type = 'RANGE' "
        + " THEN sv.price_max END FROM services sv WHERE sv.id = appointments.service_id) END) AS price_max";

    private final JdbcTemplate jdbc;
    private final com.booksy.platform.audit.AuditLogService audit;
    private final ConsentFormService consentForms;

    public BookingAppointmentService(JdbcTemplate jdbc, com.booksy.platform.audit.AuditLogService audit,
                                     ConsentFormService consentForms) {
        this.jdbc = jdbc;
        this.audit = audit;
        this.consentForms = consentForms;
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
            a.setClientAddress(rs.getString("client_address"));
            a.setTravelFee(rs.getBigDecimal("travel_fee"));
            a.setClientAlert(rs.getBoolean("client_alert"));
            // #35: deposit columns (NOT NULL DEFAULT 0/false since V41; requested-at nullable since V71)
            a.setDepositAmount(rs.getBigDecimal("deposit_amount"));
            a.setDepositPaid(rs.getBoolean("deposit_paid"));
            java.sql.Timestamp requestedAt = rs.getTimestamp("deposit_requested_at");
            a.setDepositRequestedAt(requestedAt != null ? requestedAt.toLocalDateTime() : null);
            a.setOverrideApplied(rs.getBoolean("override_applied"));
            a.setOverrideReason(rs.getString("override_reason"));
            a.setOverrideBy(rs.getObject("override_by", Long.class));
            a.setOverrideByName(rs.getString("override_by_name"));
            java.sql.Timestamp ovAt = rs.getTimestamp("override_at");
            a.setOverrideAt(ovAt != null ? ovAt.toLocalDateTime() : null);
            a.setPaymentPreference(rs.getString("payment_preference"));
            a.setGiftCardCode(rs.getString("gift_card_code"));
            // The till has to show the discount the customer was promised when they booked.
            a.setPromoCode(rs.getString("promo_code"));
            // Services booked together in one visit: the calendar groups them on this.
            a.setVisitId(rs.getObject("visit_id", java.util.UUID.class));
            a.setSeriesId(rs.getObject("series_id", java.util.UUID.class));
            a.setPackageServiceId(rs.getObject("package_service_id", Long.class));
            a.setPackageStep(rs.getObject("package_step", Integer.class));
            a.setPackageParty(rs.getObject("package_party", Integer.class));
            a.setPackageLead(rs.getBoolean("package_lead"));
            a.setGuestName(rs.getString("guest_name"));
            a.setClientAnswers(rs.getString("client_answers"));
            a.setCancelledBy(rs.getString("cancelled_by"));
            a.setCancellationNote(rs.getString("cancellation_note"));
            a.setLateMinutes(rs.getObject("late_minutes", Integer.class));
            a.setLateNotedAt(rs.getObject("late_noted_at", java.time.LocalDateTime.class));
            a.setPrepaidAmount(rs.getBigDecimal("prepaid_amount"));
            a.setPointsDiscount(rs.getBigDecimal("points_discount"));
            a.setPaidAmount(rs.getBigDecimal("paid_amount"));
            a.setPriceType(rs.getString("price_type"));
            a.setPriceMax(rs.getBigDecimal("price_max"));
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

    /**
     * FG-W2-02: the price to charge when {@code staffId} performs the service — their own if
     * they set one, else {@code fallback} (the service's price).
     */
    public BigDecimal staffPrice(long serviceId, long staffId, BigDecimal fallback) {
        if (staffId <= 0) return fallback;
        List<BigDecimal> rows = jdbc.queryForList(
                "SELECT price FROM service_staff_assignments WHERE service_id = ? AND staff_id = ? AND price IS NOT NULL",
                BigDecimal.class, serviceId, staffId);
        return rows.isEmpty() ? fallback : rows.get(0);
    }

    /** Serialise writes for this staff member's day (see CustomerBookingService#lockStaffDay). */
    public void lockStaffDay(long staffId, LocalDate date) {
        CustomerBookingService.lockStaffDay(jdbc, staffId, date);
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
        for (BookingConflict c : scheduleClashes(staffId, date, start, end, newServiceId, excludeId)) {
            if ("BUFFER_CONFLICT".equals(c.type())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "This time is within another booking's buffer for the selected staff member");
            }
        }
    }

    /**
     * Every other booking of this staff member that this window runs into: a real overlap
     * is DOUBLE_BOOKING (with the other booking's start and client, for the salon's confirm
     * dialog), a clash only through the services' padding is BUFFER_CONFLICT.
     */
    public List<BookingConflict> scheduleClashes(long staffId, LocalDate date, LocalTime start, LocalTime end,
                                                 long newServiceId, Long excludeId) {
        List<BookingConflict> out = new ArrayList<>();
        if (staffId <= 0 || date == null || start == null || end == null) return out;
        int[] newPad = servicePadding(newServiceId);
        StringBuilder sql = new StringBuilder(
                "SELECT a.start_time, a.end_time, a.client_name, COALESCE(s.padding_before, 0) AS pb, COALESCE(s.padding_after, 0) AS pa "
                + "FROM appointments a LEFT JOIN services s ON s.id = a.service_id "
                + "WHERE a.staff_id = ? AND a.appointment_date = ? AND a.status NOT IN ('CANCELLED', 'NO_SHOW', 'COMPLETED')");
        List<Object> args = new ArrayList<>(List.of(staffId, date));
        if (excludeId != null) {
            sql.append(" AND a.id <> ?");
            args.add(excludeId);
        }
        sql.append(" ORDER BY a.start_time");
        for (Map<String, Object> r : jdbc.queryForList(sql.toString(), args.toArray())) {
            LocalTime es = ((java.sql.Time) r.get("start_time")).toLocalTime();
            LocalTime ee = ((java.sql.Time) r.get("end_time")).toLocalTime();
            String client = r.get("client_name") == null ? "" : String.valueOf(r.get("client_name"));
            if (start.isBefore(ee) && end.isAfter(es)) {
                out.add(BookingConflict.of("DOUBLE_BOOKING",
                        "There is already a booking at this time: " + es + (client.isEmpty() ? "" : " " + client),
                        Map.of("start", es.toString(), "end", ee.toString(), "client", client)));
                continue;
            }
            int epb = ((Number) r.get("pb")).intValue();
            int epa = ((Number) r.get("pa")).intValue();
            if (newPad[0] == 0 && newPad[1] == 0 && epb == 0 && epa == 0) {
                continue; // no buffer anywhere
            }
            if (BookingPadding.bufferOverlaps(start, end, newPad[0], newPad[1], es, ee, epb, epa)) {
                out.add(BookingConflict.of("BUFFER_CONFLICT",
                        "This time is within another booking's buffer: " + es + (client.isEmpty() ? "" : " " + client),
                        Map.of("start", es.toString(), "end", ee.toString(), "client", client)));
            }
        }
        return out;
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
        return insertIfSlotFree(a, req, now, null);
    }

    /** Who forced a booking past its conflicts, and why (stored on the row). */
    public record OverrideInfo(String reason, Long userId, String userName, LocalDateTime at) {}

    /** Display name of a user for the override record, or null. */
    public String userDisplayName(Long userId) {
        if (userId == null) return null;
        try {
            List<String> n = jdbc.queryForList(
                    "SELECT NULLIF(TRIM(COALESCE(first_name,'') || ' ' || COALESCE(last_name,'')), '') FROM users WHERE id = ?",
                    String.class, userId);
            return n.isEmpty() ? null : n.get(0);
        } catch (RuntimeException e) {
            return null;
        }
    }

    /**
     * As {@link #insertIfSlotFree(Appointment, BookingRequestValues, LocalDateTime)}; with a
     * non-null {@code override} the booking is saved even when it overlaps another one (the
     * row is flagged, which exempts it from the exclusion constraint).
     */
    public long insertIfSlotFree(Appointment a, BookingRequestValues req, LocalDateTime now, OverrideInfo override) {
        Long staffIdParam = a.getStaffId() > 0 ? a.getStaffId() : null;
        Number id;
        try {
            List<Object> args = new ArrayList<>();
            args.add(a.getBusinessId()); args.add(staffIdParam); args.add(req.clientId()); args.add(a.getServiceId());
            args.add(a.getAppointmentDate()); args.add(Time.valueOf(a.getStartTime())); args.add(Time.valueOf(a.getEndTime()));
            args.add(a.getStatus()); args.add("PENDING"); args.add(Timestamp.valueOf(now)); args.add(Timestamp.valueOf(now));
            args.add(a.getServiceName()); args.add(a.getClientName()); args.add(req.clientPhone()); args.add(req.clientEmail());
            args.add(a.getPrice() != null ? a.getPrice() : req.price()); args.add(req.color()); args.add(req.notes());
            args.add(req.idempotencyKey());
            args.add(override != null); args.add(override == null ? null : override.reason());
            args.add(override == null ? null : override.userId()); args.add(override == null ? null : override.userName());
            args.add(override == null ? null : Timestamp.valueOf(override.at()));
            args.add(a.getVisitId()); // H-01: null unless one service of a multi-service visit
            args.add(a.getSeriesId()); // recurring series, else null
            String guard = "";
            if (override == null) {
                guard = "WHERE NOT EXISTS ("
                    + "  SELECT 1 FROM appointments "
                    // #156: an unassigned booking (staff_id IS NULL) is not a real resource.
                    + "  WHERE staff_id = ? AND staff_id IS NOT NULL AND appointment_date = ? AND status NOT IN ('CANCELLED', 'NO_SHOW', 'COMPLETED') "
                    + "  AND start_time < ? AND end_time > ?) ";
                args.add(staffIdParam); args.add(a.getAppointmentDate()); args.add(req.endTime()); args.add(req.startTime());
            }
            id = jdbc.queryForObject(
                "INSERT INTO appointments (business_id, staff_id, client_id, service_id, appointment_date, start_time, end_time, "
                + "status, payment_status, created_at, updated_at, service_name, client_name, client_phone, client_email, price, "
                + "color, notes, idempotency_key, override_applied, override_reason, override_by, override_by_name, override_at, "
                + "visit_id, series_id, booking_source) "
                + "SELECT ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'hub' "
                + guard + "RETURNING id",
                Number.class, args.toArray());
        } catch (EmptyResultDataAccessException e) {
            // WHERE NOT EXISTS matched → 0 rows inserted → RETURNING produced nothing.
            throw new ResponseStatusException(HttpStatus.CONFLICT, SLOT_TAKEN);
        } catch (DataIntegrityViolationException e) {
            // The EXCLUDE constraint fired (two requests raced the WHERE NOT EXISTS) — or some
            // other integrity error, which must not be reported as a taken slot.
            throw integrityError(e);
        }
        if (id == null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, SLOT_TAKEN);
        }
        // FG-W4-02: a service with a consent form opens it for this visit (signed link, no login).
        consentForms.openForAppointment(id.longValue());
        // The row got its public_id from the column default; carry it on the entity the caller returns.
        try {
            List<java.util.UUID> pub = jdbc.queryForList(
                    "SELECT public_id FROM appointments WHERE id = ?", java.util.UUID.class, id.longValue());
            if (!pub.isEmpty()) a.setPublicId(pub.get(0));
        } catch (RuntimeException ignored) { /* the booking is saved; the id is looked up on read */ }
        audit.record(a.getBusinessId(), null, "POST", "bookings", String.valueOf(a.getPublicId()), "/api/bookings",
                201, "POST bookings (hub)");
        return id.longValue();
    }

    /**
     * Atomic conflict-check + update. 409 if another non-cancelled appointment for this
     * staff overlaps the new window (#48); 404 if the booking is gone.
     */
    public void updateIfSlotFree(long bookingId, Appointment a, BookingRequestValues req) {
        updateIfSlotFree(bookingId, a, req, null);
    }

    /**
     * As above; with a non-null {@code override} the overlap guard is skipped and the row is
     * flagged. Without one the override flags are cleared (a clean move is a clean booking).
     */
    public void updateIfSlotFree(long bookingId, Appointment a, BookingRequestValues req, OverrideInfo override) {
        Long staffIdParam = a.getStaffId() > 0 ? a.getStaffId() : null;
        int rows;
        try {
            List<Object> args = new ArrayList<>();
            args.add(a.getBusinessId()); args.add(staffIdParam); args.add(req.clientId()); args.add(a.getServiceId());
            args.add(a.getAppointmentDate()); args.add(Time.valueOf(a.getStartTime())); args.add(Time.valueOf(a.getEndTime()));
            args.add(a.getStatus()); args.add(Timestamp.valueOf(LocalDateTime.now()));
            args.add(a.getServiceName()); args.add(a.getClientName()); args.add(req.clientPhone()); args.add(req.clientEmail());
            args.add(a.getPrice() != null ? a.getPrice() : req.price()); args.add(req.color()); args.add(req.notes());
            args.add(override != null); args.add(override == null ? null : override.reason());
            args.add(override == null ? null : override.userId()); args.add(override == null ? null : override.userName());
            args.add(override == null ? null : Timestamp.valueOf(override.at()));
            args.add(bookingId);
            String guard = "";
            if (override == null) {
                guard = " AND NOT EXISTS ("
                    + "  SELECT 1 FROM appointments c WHERE c.staff_id = ? AND c.staff_id IS NOT NULL AND c.appointment_date = ? "
                    + "  AND c.status NOT IN ('CANCELLED', 'NO_SHOW', 'COMPLETED') AND c.id != ? AND c.start_time < ? AND c.end_time > ?)";
                args.add(staffIdParam); args.add(a.getAppointmentDate()); args.add(bookingId);
                args.add(Time.valueOf(req.endTime())); args.add(Time.valueOf(req.startTime()));
            }
            rows = jdbc.update(
                // B-03: an owner-side move/edit that did not send the customer's identity must not wipe it
                // (a NULL client_email made the booking vanish from the customer's app, and no notice went out).
                "UPDATE appointments SET business_id = ?, staff_id = ?, client_id = COALESCE(CAST(? AS bigint), client_id), "
                + "service_id = ?, appointment_date = ?, "
                + "start_time = ?, end_time = ?, status = ?, updated_at = ?, service_name = ?, "
                + "client_name = COALESCE(NULLIF(?, ''), client_name), "
                + "client_phone = COALESCE(NULLIF(?, ''), client_phone), client_email = COALESCE(NULLIF(?, ''), client_email), "
                + "price = ?, color = ?, notes = ?, "
                + "override_applied = ?, override_reason = ?, override_by = ?, override_by_name = ?, override_at = ? "
                + "WHERE id = ?" + guard,
                args.toArray());
        } catch (DataIntegrityViolationException e) {
            throw integrityError(e);
        }
        if (rows == 0) {
            boolean stillExists = Boolean.TRUE.equals(jdbc.queryForObject(
                    "SELECT EXISTS(SELECT 1 FROM appointments WHERE id = ?)", Boolean.class, bookingId));
            throw stillExists
                    ? new ResponseStatusException(HttpStatus.CONFLICT, SLOT_TAKEN)
                    : new ResponseStatusException(HttpStatus.NOT_FOUND, "Booking not found: " + bookingId);
        }
    }

    /** 23P01 = exclusion_violation (the staff overlap constraint); anything else is a data problem. */
    static ResponseStatusException integrityError(DataIntegrityViolationException e) {
        Throwable c = e;
        while (c != null) {
            if (c instanceof java.sql.SQLException sql && "23P01".equals(sql.getSQLState())) {
                return new ResponseStatusException(HttpStatus.CONFLICT, SLOT_TAKEN);
            }
            c = c.getCause();
        }
        org.slf4j.LoggerFactory.getLogger(BookingAppointmentService.class)
                .warn("Booking not saved, integrity error: {}", e.getMostSpecificCause().getMessage());
        return new ResponseStatusException(HttpStatus.BAD_REQUEST,
                "The booking could not be saved: one of the fields is invalid or too long");
    }

    public void markStatus(long bookingId, String status) {
        jdbc.update("UPDATE appointments SET status = ?, updated_at = ? WHERE id = ?",
                status, Timestamp.valueOf(LocalDateTime.now()), bookingId);
    }

    /** H-01: true when {@code visitId} already groups appointments of a different salon. */
    public boolean visitBelongsToOtherBusiness(java.util.UUID visitId, long businessId) {
        return visitBelongsElsewhere(visitId, businessId, null, null, false);
    }

    /**
     * H-01 / review R-7 / R-7b: true when {@code visitId} already groups appointments of a different
     * salon, or of a different client (client id or email). Walk-ins with no id and no email are told
     * apart by name and phone, so two anonymous walk-ins cannot be spliced into one visit.
     */
    public boolean visitBelongsElsewhere(java.util.UUID visitId, long businessId, Integer clientId, String clientEmail,
                                         String clientName, String clientPhone) {
        return visitBelongsElsewhere(visitId, businessId, clientId, clientEmail, clientName, clientPhone, true);
    }

    private boolean visitBelongsElsewhere(java.util.UUID visitId, long businessId, Integer clientId, String clientEmail,
                                          boolean sameClient) {
        return visitBelongsElsewhere(visitId, businessId, clientId, clientEmail, null, null, sameClient);
    }

    private boolean visitBelongsElsewhere(java.util.UUID visitId, long businessId, Integer clientId, String clientEmail,
                                          String clientName, String clientPhone, boolean sameClient) {
        // The hub sends a typed name/phone, never a client id: the first service of a visit makes
        // the server resolve (or create) the client record and store its id, so the next service
        // arrives without an id while its rows already carry one. Comparing ids then split every
        // multi-service visit of a typed client ("Unknown visit", whole visit rolled back).
        // With no id in the request, the client is told apart by email, then by name + phone.
        boolean byId = clientId != null;
        String sql = "SELECT EXISTS (SELECT 1 FROM appointments WHERE visit_id = ? AND (business_id <> ?"
                + (sameClient ? (byId ? " OR COALESCE(client_id, -1) <> COALESCE(?, -1)" : "")
                        + " OR LOWER(COALESCE(client_email, '')) <> LOWER(COALESCE(?, ''))"
                        + " OR (" + (byId ? "client_id IS NULL AND " : "") + "COALESCE(client_email, '') = ''"
                        + " AND (LOWER(TRIM(COALESCE(client_name, ''))) <> LOWER(TRIM(COALESCE(?, '')))"
                        + " OR TRIM(COALESCE(client_phone, '')) <> TRIM(COALESCE(?, ''))))" : "")
                + "))";
        String email = clientEmail == null ? null : clientEmail.trim();
        Object[] args = !sameClient ? new Object[] {visitId, businessId}
                : byId ? new Object[] {visitId, businessId, clientId, email, clientName, clientPhone}
                : new Object[] {visitId, businessId, email, clientName, clientPhone};
        return Boolean.TRUE.equals(jdbc.queryForObject(sql, Boolean.class, args));
    }

    /** The other appointments of a multi-service visit, in time order (the given one excluded). */
    public List<Map<String, Object>> visitSiblings(java.util.UUID visitId, long excludingId) {
        return jdbc.queryForList(
                "SELECT a.id, a.status, a.payment_status, a.start_time, a.end_time, a.price, a.service_name "
                + "FROM appointments a WHERE a.visit_id = ? AND a.id <> ? ORDER BY a.start_time, a.id",
                visitId, excludingId);
    }

    /** The not-yet-cancelled, not-yet-past occurrences of a series in this salon (ids + dates). */
    public List<java.util.Map<String, Object>> remainingInSeries(long businessId, java.util.UUID seriesId, java.time.LocalDate onOrAfter) {
        return jdbc.queryForList("SELECT id, appointment_date, start_time, status, payment_status FROM appointments "
                + "WHERE series_id = ? AND business_id = ? AND status <> 'CANCELLED' AND appointment_date >= ? "
                + "ORDER BY appointment_date, start_time", seriesId, businessId, onOrAfter);
    }

    /** The salon cancelled it: record who, when, and the message it gave the customer (<= 500). */
    public void markCancelledBySalon(long bookingId, String note) {
        String clean = note == null || note.isBlank() ? null : note.trim().substring(0, Math.min(note.trim().length(), 500));
        jdbc.update("UPDATE appointments SET status = 'CANCELLED', cancelled_at = NOW(), cancelled_by = 'SALON', "
                + "cancellation_note = ?, updated_at = NOW() WHERE id = ?", clean, bookingId);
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
