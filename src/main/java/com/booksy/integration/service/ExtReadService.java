package com.booksy.integration.service;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/**
 * FG-W5-11: what the open API reads. Every query is filtered by the key's own salon, which is the
 * first bind parameter of each one; ids that leave are public UUIDs, never row numbers.
 */
@Service
@RequiredArgsConstructor
public class ExtReadService {

    private static final java.util.Set<String> STATUSES =
            java.util.Set.of("PENDING", "CONFIRMED", "COMPLETED", "CANCELLED", "NO_SHOW");

    private final JdbcTemplate jdbc;

    static int limit(Integer v) {
        return v == null ? 50 : Math.max(1, Math.min(v, 200));
    }

    static int offset(Integer v) {
        return v == null ? 0 : Math.max(0, v);
    }

    public List<Map<String, Object>> services(long businessId, Integer limit, Integer offset) {
        return jdbc.query("SELECT public_id, name, description, duration, price, COALESCE(is_active, true) AS active "
                + "FROM services WHERE business_id = ? AND COALESCE(is_active, true) AND visible ORDER BY name LIMIT ? OFFSET ?",
                (rs, n) -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", rs.getObject("public_id", UUID.class));
                    m.put("name", rs.getString("name"));
                    m.put("description", rs.getString("description"));
                    m.put("durationMinutes", rs.getInt("duration"));
                    m.put("price", rs.getBigDecimal("price"));
                    return m;
                }, businessId, limit(limit), offset(offset));
    }

    public List<Map<String, Object>> staff(long businessId, Integer limit, Integer offset) {
        return jdbc.query("SELECT public_id, name, position FROM staff "
                + "WHERE business_id = ? AND COALESCE(is_active, true) ORDER BY name LIMIT ? OFFSET ?",
                (rs, n) -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", rs.getObject("public_id", UUID.class));
                    m.put("name", rs.getString("name"));
                    m.put("position", rs.getString("position"));
                    return m;
                }, businessId, limit(limit), offset(offset));
    }

    private static final String BOOKING_SELECT =
            "SELECT a.public_id, a.status, a.appointment_date, a.start_time, a.end_time, a.client_name, a.client_phone, "
            + "a.client_email, a.price, a.payment_status, a.notes, a.booking_source, "
            + "(SELECT public_id FROM services s WHERE s.id = a.service_id) AS service_id, "
            + "(SELECT public_id FROM staff st WHERE st.id = a.staff_id) AS staff_id, "
            + "(SELECT public_id FROM clients c WHERE c.id = a.client_id) AS client_id "
            + "FROM appointments a WHERE a.business_id = ? ";

    private static Map<String, Object> booking(java.sql.ResultSet rs) throws java.sql.SQLException {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", rs.getObject("public_id", UUID.class));
        m.put("status", rs.getString("status"));
        m.put("date", rs.getObject("appointment_date", LocalDate.class));
        m.put("startTime", rs.getObject("start_time", java.time.LocalTime.class));
        m.put("endTime", rs.getObject("end_time", java.time.LocalTime.class));
        m.put("serviceId", rs.getObject("service_id", UUID.class));
        m.put("staffId", rs.getObject("staff_id", UUID.class));
        m.put("clientId", rs.getObject("client_id", UUID.class));
        m.put("clientName", rs.getString("client_name"));
        m.put("clientPhone", rs.getString("client_phone"));
        m.put("clientEmail", rs.getString("client_email"));
        m.put("price", rs.getBigDecimal("price"));
        m.put("paymentStatus", rs.getString("payment_status"));
        m.put("notes", rs.getString("notes"));
        m.put("source", rs.getString("booking_source"));
        return m;
    }

    public List<Map<String, Object>> bookings(long businessId, LocalDate from, LocalDate to, String status,
                                              Integer limit, Integer offset) {
        StringBuilder sql = new StringBuilder(BOOKING_SELECT);
        List<Object> args = new ArrayList<>();
        args.add(businessId);
        LocalDate f = from != null ? from : LocalDate.now().minusDays(30);
        LocalDate t = to != null ? to : f.plusDays(90);
        if (t.isBefore(f) || java.time.temporal.ChronoUnit.DAYS.between(f, t) > 366) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "from..to must be a range of at most 366 days");
        }
        sql.append("AND a.appointment_date BETWEEN ? AND ? ");
        args.add(f);
        args.add(t);
        if (status != null && !status.isBlank()) {
            String s = status.trim().toUpperCase(java.util.Locale.ROOT);
            if (!STATUSES.contains(s)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown status");
            sql.append("AND a.status = ? ");
            args.add(s);
        }
        sql.append("ORDER BY a.appointment_date, a.start_time LIMIT ? OFFSET ?");
        args.add(limit(limit));
        args.add(offset(offset));
        return jdbc.query(sql.toString(), (rs, n) -> booking(rs), args.toArray());
    }

    public Map<String, Object> booking(long businessId, UUID publicId) {
        List<Map<String, Object>> rows = jdbc.query(BOOKING_SELECT + "AND a.public_id = ?",
                (rs, n) -> booking(rs), businessId, publicId);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Booking not found");
        return rows.get(0);
    }

    public List<Map<String, Object>> clients(long businessId, Integer limit, Integer offset) {
        return jdbc.query("SELECT public_id, first_name, last_name, email, phone, created_at FROM clients "
                + "WHERE business_id = ? AND COALESCE(status, 'ACTIVE') <> 'DELETED' ORDER BY id LIMIT ? OFFSET ?",
                (rs, n) -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", rs.getObject("public_id", UUID.class));
                    m.put("firstName", rs.getString("first_name"));
                    m.put("lastName", rs.getString("last_name"));
                    m.put("email", rs.getString("email"));
                    m.put("phone", rs.getString("phone"));
                    m.put("createdAt", rs.getTimestamp("created_at") == null ? null
                            : rs.getTimestamp("created_at").toInstant());
                    return m;
                }, businessId, limit(limit), offset(offset));
    }
}
