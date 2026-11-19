package com.booksy.booking.service;

import java.security.SecureRandom;
import java.time.LocalDate;
import java.util.Base64;
import java.util.List;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.booking.util.IcsWriter;

/**
 * #284: staff calendar subscription feeds + single-appointment .ics downloads —
 * standard "subscribe to my calendar" / "add to calendar" functionality, completely
 * absent from this codebase before now.
 */
@Service
public class CalendarFeedService {

    private final JdbcTemplate jdbc;
    private static final SecureRandom RANDOM = new SecureRandom();

    public CalendarFeedService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Returns the staff member's existing feed token, generating one on first request. */
    @Transactional
    public String getOrCreateToken(long staffId) {
        List<String> existing = jdbc.queryForList(
                "SELECT token FROM calendar_feed_tokens WHERE staff_id = ?", String.class, staffId);
        if (!existing.isEmpty()) return existing.get(0);

        String token = generateToken();
        jdbc.update("INSERT INTO calendar_feed_tokens (staff_id, token) VALUES (?, ?)", staffId, token);
        return token;
    }

    /**
     * The .ics feed for a token — every non-cancelled appointment for that staff
     * member from today onward. An unknown/revoked token is a 404, never a 500 (a
     * calendar app polling a dead subscription should see a clean "not found").
     */
    public String feedForToken(String token) {
        Long staffId = jdbc.query("SELECT staff_id FROM calendar_feed_tokens WHERE token = ?",
                rs -> rs.next() ? rs.getLong(1) : null, token);
        if (staffId == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Unknown calendar feed");
        }

        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT id, service_name, client_name, appointment_date, start_time, end_time "
                + "FROM appointments WHERE staff_id = ? AND status <> 'CANCELLED' AND appointment_date >= ? "
                + "ORDER BY appointment_date, start_time",
                staffId, LocalDate.now());

        List<IcsWriter.Event> events = rows.stream().map(r -> new IcsWriter.Event(
                "appointment-" + r.get("id") + "@booksy",
                String.valueOf(r.getOrDefault("service_name", "Appointment")),
                "Client: " + firstName(r.get("client_name")),
                toLocalDate(r.get("appointment_date")),
                toLocalTime(r.get("start_time")),
                toLocalTime(r.get("end_time"))
        )).toList();

        return IcsWriter.write(events);
    }

    /**
     * A single appointment's .ics, for a customer's own booking — scoped by
     * {@code clientEmail} so one customer can never download another's event by
     * guessing an id (same ownership check {@code CustomerBookingService} uses).
     */
    public String icsForCustomerAppointment(long appointmentId, String clientEmail) {
        Map<String, Object> row;
        try {
            row = jdbc.queryForMap(
                    "SELECT id, service_name, client_email, appointment_date, start_time, end_time, business_id "
                    + "FROM appointments WHERE id = ?", appointmentId);
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Booking not found");
        }
        String owner = (String) row.get("client_email");
        if (owner == null || !owner.equalsIgnoreCase(clientEmail)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "This booking does not belong to you");
        }

        IcsWriter.Event event = new IcsWriter.Event(
                "appointment-" + row.get("id") + "@booksy",
                String.valueOf(row.getOrDefault("service_name", "Appointment")),
                null,
                toLocalDate(row.get("appointment_date")),
                toLocalTime(row.get("start_time")),
                toLocalTime(row.get("end_time")));
        return IcsWriter.write(List.of(event));
    }

    /** Replaces the staff member's feed token: the old subscription URL stops working. */
    @Transactional
    public String regenerateToken(long staffId) {
        String token = generateToken();
        int updated = jdbc.update("UPDATE calendar_feed_tokens SET token = ? WHERE staff_id = ?", token, staffId);
        if (updated == 0) {
            jdbc.update("INSERT INTO calendar_feed_tokens (staff_id, token) VALUES (?, ?)", staffId, token);
        }
        return token;
    }

    /** Only the first name goes into the shared feed; the salon's calendar keeps the full name. */
    private static String firstName(Object clientName) {
        String name = clientName == null ? "" : clientName.toString().trim();
        if (name.isEmpty()) return "Walk-in";
        return name.split("\\s+")[0];
    }

    private static String generateToken() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    // #284: JdbcTemplate's raw-Map row mapping returns java.sql.Date/Time (the JDBC
    // driver's default getObject() type for DATE/TIME columns), not java.time types —
    // a direct (LocalDate) cast throws ClassCastException. toLocalDate()/toLocalTime()
    // convert whichever concrete type actually comes back.
    private static LocalDate toLocalDate(Object v) {
        if (v instanceof LocalDate d) return d;
        if (v instanceof java.sql.Date d) return d.toLocalDate();
        return null;
    }

    private static java.time.LocalTime toLocalTime(Object v) {
        if (v instanceof java.time.LocalTime t) return t;
        if (v instanceof java.sql.Time t) return t.toLocalTime();
        return null;
    }
}
