package com.booksy.booking.service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.PublicIdKind;

/**
 * FG-W2-03: a salon moves its future bookings from another calendar (ICS or a CSV export). The
 * hub parses the file, maps its columns, and maps every staff and service name to a salon's own
 * staff and service. {@link #plan} classifies each row — NEW, CONFLICT (overlaps a booking the
 * staff already has, or an earlier row of this file), or ERROR with the reason (bad date or time,
 * past date, staff or service not mapped to this salon). {@link #run} inserts the NEW rows in one
 * transaction with booking_source = 'import'. Nothing is e-mailed for an imported booking and the
 * automatic reminders skip it. Client fields are kept on the booking only (no client record is
 * created or linked).
 */
@Service
public class BookingImport {

    public static final int MAX_ROWS = 2000;
    static final int DEFAULT_DURATION_MINUTES = 60;

    static final String NEW = "NEW", CONFLICT = "CONFLICT", ERROR = "ERROR";

    /** One mapped row as the hub sends it. Any field may be missing. */
    public record Row(String date, String startTime, String endTime,
            @IdOf(PublicIdKind.STAFF) Long staffId, @IdOf(PublicIdKind.SERVICE) Long serviceId,
            String clientName, String clientPhone, String clientEmail, String price, String note) {}

    /** What happens to row {@code row} (1-based, as in the file). */
    public record Outcome(int row, String status, String reason, String date, String startTime, String endTime,
            String clientName) {}

    public record Plan(List<Outcome> rows, Map<String, Integer> counts) {}

    /** A row that passed validation, with the times and prices the insert needs. */
    record Clean(int row, long staffId, long serviceId, LocalDate date, LocalTime start, LocalTime end,
            String serviceName, String clientName, String clientPhone, String clientEmail, BigDecimal price,
            String note) {}

    private final JdbcTemplate jdbc;
    private final com.booksy.platform.audit.AuditLogService audit;

    public BookingImport(JdbcTemplate jdbc, com.booksy.platform.audit.AuditLogService audit) {
        this.jdbc = jdbc;
        this.audit = audit;
    }

    public Plan plan(long businessId, List<Row> rows) {
        return classify(businessId, rows).plan();
    }

    private record Classified(Plan plan, List<Clean> clean) {}

    private Classified classify(long businessId, List<Row> rows) {
        if (rows == null || rows.isEmpty()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "No rows");
        if (rows.size() > MAX_ROWS) {
            throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "At most " + MAX_ROWS + " rows per import");
        }
        LocalDate today = LocalDate.now(SalonClock.zoneOf(jdbc, businessId));
        List<Outcome> out = new ArrayList<>();
        List<Clean> clean = new ArrayList<>();
        // Bookings accepted earlier in this same file, per staff and date — they block later overlaps too.
        List<Clean> accepted = new ArrayList<>();
        for (int i = 0; i < rows.size(); i++) {
            Row r = rows.get(i);
            int n = i + 1;
            String shown = r == null || r.date() == null ? null : r.date();
            String why = null;
            Clean c = null;
            try {
                c = normalise(businessId, n, r, today);
            } catch (IllegalArgumentException e) {
                why = e.getMessage();
            }
            if (why == null && c != null) {
                why = overlaps(c, accepted);
                if (why == null) {
                    accepted.add(c);
                    clean.add(c);
                    out.add(new Outcome(n, NEW, null, shown, r.startTime(), r.endTime(), r.clientName()));
                    continue;
                }
                out.add(new Outcome(n, CONFLICT, why, shown, r.startTime(), r.endTime(), r.clientName()));
                continue;
            }
            out.add(new Outcome(n, ERROR, why, shown, r == null ? null : r.startTime(), r == null ? null : r.endTime(),
                    r == null ? null : r.clientName()));
        }
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (String s : List.of(NEW, CONFLICT, ERROR)) counts.put(s, 0);
        for (Outcome o : out) counts.merge(o.status(), 1, Integer::sum);
        return new Classified(new Plan(out, counts), clean);
    }

    /** Throws IllegalArgumentException with the reason the row cannot be imported. */
    private Clean normalise(long businessId, int n, Row r, LocalDate today) {
        if (r == null) throw new IllegalArgumentException("Empty row");
        LocalDate date;
        try {
            date = LocalDate.parse(trim(r.date()));
        } catch (Exception e) {
            throw new IllegalArgumentException("Date must be YYYY-MM-DD");
        }
        if (date.isBefore(today)) throw new IllegalArgumentException("Past booking — only future bookings are imported");
        LocalTime start = time(r.startTime(), "Start time must be HH:MM");
        if (r.staffId() == null) throw new IllegalArgumentException("Staff not mapped to a salon staff member");
        if (r.serviceId() == null) throw new IllegalArgumentException("Service not mapped to a salon service");
        Integer staffOk = jdbc.queryForObject("SELECT COUNT(*) FROM staff WHERE id = ? AND business_id = ?",
                Integer.class, r.staffId(), businessId);
        if (staffOk == null || staffOk == 0) throw new IllegalArgumentException("Staff not mapped to a salon staff member");
        Map<String, Object> svc;
        try {
            svc = jdbc.queryForMap("SELECT name, duration, price FROM services WHERE id = ? AND business_id = ?",
                    r.serviceId(), businessId);
        } catch (Exception e) {
            throw new IllegalArgumentException("Service not mapped to a salon service");
        }
        String serviceName = String.valueOf(svc.get("name"));
        LocalTime end = trim(r.endTime()) == null
                ? start.plusMinutes(svc.get("duration") == null ? DEFAULT_DURATION_MINUTES : ((Number) svc.get("duration")).intValue())
                : time(r.endTime(), "End time must be HH:MM");
        if (!end.isAfter(start)) throw new IllegalArgumentException("End must be after start");
        BigDecimal price = null;
        if (trim(r.price()) != null) {
            try {
                price = new BigDecimal(trim(r.price()).replace(',', '.'));
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("Price must be a number");
            }
        } else if (svc.get("price") instanceof BigDecimal p) {
            price = p;
        }
        return new Clean(n, r.staffId(), r.serviceId(), date, start, end, serviceName,
                trim(r.clientName()), trim(r.clientPhone()), trim(r.clientEmail()), price, trim(r.note()));
    }

    /** The reason this row overlaps, or null. Checks existing bookings, then earlier rows of the file. */
    private String overlaps(Clean c, List<Clean> accepted) {
        Integer existing = jdbc.queryForObject(
                "SELECT COUNT(*) FROM appointments WHERE staff_id = ? AND appointment_date = ? "
                + "AND status <> 'CANCELLED' AND start_time < ? AND end_time > ?",
                Integer.class, c.staffId(), c.date(), c.end(), c.start());
        if (existing != null && existing > 0) return "Overlaps an existing booking of this staff member";
        for (Clean a : accepted) {
            if (a.staffId() == c.staffId() && a.date().equals(c.date())
                    && a.start().isBefore(c.end()) && c.start().isBefore(a.end())) {
                return "Overlaps row " + a.row() + " of this file";
            }
        }
        return null;
    }

    /** Inserts the rows that pass the plan. Everything is in one transaction. */
    @Transactional
    public Plan run(long businessId, List<Row> rows) {
        Classified cl = classify(businessId, rows);
        for (Clean c : cl.clean()) {
            java.util.UUID publicId = jdbc.queryForObject(
                    "INSERT INTO appointments (business_id, staff_id, client_id, service_id, appointment_date, start_time, "
                    + "end_time, status, payment_status, created_at, updated_at, service_name, client_name, client_phone, "
                    + "client_email, price, notes, booking_source) "
                    + "VALUES (?, ?, NULL, ?, ?, ?, ?, 'CONFIRMED', NULL, NOW(), NOW(), ?, ?, ?, ?, ?, ?, 'import') "
                    + "RETURNING public_id",
                    java.util.UUID.class,
                    businessId, c.staffId(), c.serviceId(), c.date(), c.start(), c.end(), c.serviceName(),
                    c.clientName(), c.clientPhone(), c.clientEmail(), c.price(), c.note());
            audit.record(businessId, null, "POST", "bookings", String.valueOf(publicId), "/api/bookings/import",
                    201, "POST bookings (import)");
        }
        return cl.plan();
    }

    private static String trim(String s) {
        if (s == null) return null;
        String t = s.trim();
        return t.isEmpty() ? null : t;
    }

    private static LocalTime time(String s, String error) {
        String t = trim(s);
        if (t == null) throw new IllegalArgumentException(error);
        try {
            return LocalTime.parse(t.length() == 5 ? t + ":00" : t);
        } catch (Exception e) {
            throw new IllegalArgumentException(error);
        }
    }
}
