package com.booksy.integration.service;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/**
 * Read-only data feeds for BI tools and CRMs (Power BI "Web", Google Sheets IMPORTDATA, Zapier polling).
 * Every query is bound to the key's salon (the first parameter); rows come out in (updated_at, id) order so
 * a consumer can walk them with {@code updated_since} and the {@code next} cursor without gaps or repeats.
 */
@Service
public class ExtFeedService {

    public static final int DEFAULT_LIMIT = 500;
    public static final int MAX_LIMIT = 5000;

    /** One entity: the scope that reads it, and its SELECT (alias {@code x}, columns {@code id}, {@code upd} plus data). */
    public record Entity(String name, String scope, String from, String columns, String dateColumn) {}

    private static final String UPD = "COALESCE(x.updated_at, x.created_at, TIMESTAMP '1970-01-01')";

    public static final Map<String, Entity> ENTITIES = new LinkedHashMap<>();

    static {
        ENTITIES.put("bookings", new Entity("bookings", ApiScopes.READ_BOOKINGS, "appointments x",
                "x.id AS rid, x.public_id, x.status, x.appointment_date, x.start_time, x.end_time, x.client_name, "
                        + "x.client_phone, x.client_email, x.price, x.payment_status, x.notes, x.booking_source, "
                        + "(SELECT public_id FROM services s WHERE s.id = x.service_id) AS service_id, "
                        + "(SELECT public_id FROM staff st WHERE st.id = x.staff_id) AS staff_id, "
                        + "(SELECT public_id FROM clients c WHERE c.id = x.client_id) AS client_id, ",
                "x.appointment_date"));
        ENTITIES.put("clients", new Entity("clients", ApiScopes.READ_CLIENTS, "clients x",
                "x.id AS rid, x.public_id, COALESCE(x.status, 'ACTIVE') AS status, x.first_name, x.last_name, x.email, "
                        + "x.phone, x.created_at AS created, ",
                null));
        ENTITIES.put("sales", new Entity("sales", ApiScopes.READ_SALES, "sales x",
                "x.id AS rid, x.public_id, x.sale_date, x.sale_time, x.subtotal, x.discount_amount, x.tip_amount, "
                        + "x.tax_amount, x.total, x.payment_method, x.status, x.bill_number, "
                        + "(SELECT public_id FROM appointments a WHERE a.id = x.appointment_id) AS appointment_id, "
                        + "(SELECT public_id FROM staff st WHERE st.id = x.staff_id) AS staff_id, "
                        + "(SELECT public_id FROM clients c WHERE c.id = x.client_id) AS client_id, ",
                "x.sale_date"));
        ENTITIES.put("staff", new Entity("staff", ApiScopes.READ_SERVICES, "staff x",
                "x.id AS rid, x.public_id, x.name, x.position, COALESCE(x.is_active, true) AS active, ", null));
        ENTITIES.put("services", new Entity("services", ApiScopes.READ_SERVICES, "services x",
                "x.id AS rid, x.public_id, x.name, x.description, x.duration, x.price, COALESCE(x.is_active, true) AS active, ",
                null));
    }

    private final JdbcTemplate jdbc;

    public ExtFeedService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record Page(List<Map<String, Object>> rows, String next) {}

    static int limit(Integer v) {
        return v == null ? DEFAULT_LIMIT : Math.max(1, Math.min(v, MAX_LIMIT));
    }

    /** "ts|id" in base64url; the timestamp is epoch micros so equal-second rows are not skipped. */
    static String cursor(Timestamp ts, long id) {
        Instant i = ts.toInstant();
        long micros = i.getEpochSecond() * 1_000_000L + i.getNano() / 1000;
        return Base64.getUrlEncoder().withoutPadding().encodeToString((micros + "|" + id).getBytes(StandardCharsets.UTF_8));
    }

    static Object[] parseCursor(String c) {
        try {
            String[] p = new String(Base64.getUrlDecoder().decode(c), StandardCharsets.UTF_8).split("\\|");
            long micros = Long.parseLong(p[0]);
            Timestamp ts = Timestamp.from(Instant.ofEpochSecond(Math.floorDiv(micros, 1_000_000L), Math.floorMod(micros, 1_000_000L) * 1000));
            return new Object[] {ts, Long.parseLong(p[1])};
        } catch (RuntimeException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Bad cursor");
        }
    }

    public Page page(long businessId, String entityName, LocalDate from, LocalDate to, OffsetDateTime updatedSince,
                     String cursor, Integer limit) {
        Entity e = ENTITIES.get(entityName);
        if (e == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Unknown feed");
        int lim = limit(limit);
        StringBuilder sql = new StringBuilder("SELECT ").append(e.columns()).append(UPD).append(" AS upd FROM ")
                .append(e.from()).append(" WHERE x.business_id = ?");
        List<Object> args = new ArrayList<>();
        args.add(businessId);
        // A removed client stays in the feed (so a CRM can drop it) but without its details: see row().
        if (e.dateColumn() != null) {
            if (from != null) {
                sql.append(" AND ").append(e.dateColumn()).append(" >= ?");
                args.add(from);
            }
            if (to != null) {
                sql.append(" AND ").append(e.dateColumn()).append(" <= ?");
                args.add(to);
            }
            if (from != null && to != null && java.time.temporal.ChronoUnit.DAYS.between(from, to) > 3660) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "from..to must be at most 10 years");
            }
        }
        if (updatedSince != null) {
            sql.append(" AND ").append(UPD).append(" > ?");
            args.add(Timestamp.from(updatedSince.withOffsetSameInstant(ZoneOffset.UTC).toInstant()));
        }
        if (cursor != null && !cursor.isBlank()) {
            Object[] c = parseCursor(cursor);
            sql.append(" AND (").append(UPD).append(", x.id) > (?, ?)");
            args.add(c[0]);
            args.add(c[1]);
        }
        sql.append(" ORDER BY upd, x.id LIMIT ?");
        args.add(lim + 1);

        List<Object[]> raw = new ArrayList<>();
        List<Map<String, Object>> rows = jdbc.query(sql.toString(), (rs, n) -> {
            raw.add(new Object[] {rs.getTimestamp("upd"), rs.getLong("rid")});
            return row(e, rs);
        }, args.toArray());
        String next = null;
        if (rows.size() > lim) {
            Object[] last = raw.get(lim - 1);
            next = cursor((Timestamp) last[0], (Long) last[1]);
            rows = new ArrayList<>(rows.subList(0, lim));
        }
        return new Page(rows, next);
    }

    private static Map<String, Object> row(Entity e, ResultSet rs) throws SQLException {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", rs.getObject("public_id", UUID.class));
        switch (e.name()) {
            case "bookings" -> {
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
                m.put("source", rs.getString("booking_source"));
                m.put("notes", rs.getString("notes"));
            }
            case "clients" -> {
                boolean gone = "DELETED".equals(rs.getString("status"));
                m.put("status", rs.getString("status"));
                m.put("firstName", gone ? null : rs.getString("first_name"));
                m.put("lastName", gone ? null : rs.getString("last_name"));
                m.put("email", gone ? null : rs.getString("email"));
                m.put("phone", gone ? null : rs.getString("phone"));
                m.put("createdAt", instant(rs.getTimestamp("created")));
            }
            case "sales" -> {
                m.put("date", rs.getObject("sale_date", LocalDate.class));
                m.put("time", rs.getObject("sale_time", java.time.LocalTime.class));
                m.put("appointmentId", rs.getObject("appointment_id", UUID.class));
                m.put("staffId", rs.getObject("staff_id", UUID.class));
                m.put("clientId", rs.getObject("client_id", UUID.class));
                m.put("subtotal", rs.getBigDecimal("subtotal"));
                m.put("discount", rs.getBigDecimal("discount_amount"));
                m.put("tip", rs.getBigDecimal("tip_amount"));
                m.put("tax", rs.getBigDecimal("tax_amount"));
                m.put("total", rs.getBigDecimal("total"));
                m.put("paymentMethod", rs.getString("payment_method"));
                m.put("status", rs.getString("status"));
                m.put("billNumber", rs.getString("bill_number"));
            }
            case "staff" -> {
                m.put("name", rs.getString("name"));
                m.put("position", rs.getString("position"));
                m.put("active", rs.getBoolean("active"));
            }
            default -> {
                m.put("name", rs.getString("name"));
                m.put("description", rs.getString("description"));
                m.put("durationMinutes", rs.getInt("duration"));
                BigDecimal price = rs.getBigDecimal("price");
                m.put("price", price);
                m.put("active", rs.getBoolean("active"));
            }
        }
        m.put("updatedAt", instant(rs.getTimestamp("upd")));
        return m;
    }

    /** The database stores UTC (UtcTimeZoneConfig); say so in the answer. */
    private static Instant instant(Timestamp t) {
        return t == null ? null : t.toInstant();
    }

    // ---- CSV -------------------------------------------------------------------------------------------

    /** RFC 4180, with spreadsheet formula injection defused: a text cell that would run as a formula gets a leading quote mark. */
    public static String csv(List<Map<String, Object>> rows, List<String> headerIfEmpty) {
        List<String> cols = rows.isEmpty() ? headerIfEmpty : new ArrayList<>(rows.get(0).keySet());
        StringBuilder sb = new StringBuilder();
        sb.append(String.join(",", cols)).append("\r\n");
        for (Map<String, Object> r : rows) {
            for (int i = 0; i < cols.size(); i++) {
                if (i > 0) sb.append(',');
                sb.append(cell(r.get(cols.get(i))));
            }
            sb.append("\r\n");
        }
        return sb.toString();
    }

    static String cell(Object v) {
        if (v == null) return "";
        String s = String.valueOf(v);
        if (v instanceof CharSequence && !s.isEmpty()) {
            char c = s.charAt(0);
            boolean phone = s.matches("^\\+[0-9 ()-]+$");
            if (!phone && (c == '=' || c == '+' || c == '-' || c == '@' || c == '\t' || c == '\r')) s = "'" + s;
        }
        if (s.indexOf(',') >= 0 || s.indexOf('"') >= 0 || s.indexOf('\n') >= 0 || s.indexOf('\r') >= 0) {
            s = "\"" + s.replace("\"", "\"\"") + "\"";
        }
        return s;
    }

    /** Column names of an empty page, so a spreadsheet still gets its header row. */
    public static List<String> header(String entity) {
        return switch (entity) {
            case "bookings" -> List.of("id", "status", "date", "startTime", "endTime", "serviceId", "staffId", "clientId",
                    "clientName", "clientPhone", "clientEmail", "price", "paymentStatus", "source", "notes", "updatedAt");
            case "clients" -> List.of("id", "status", "firstName", "lastName", "email", "phone", "createdAt", "updatedAt");
            case "sales" -> List.of("id", "date", "time", "appointmentId", "staffId", "clientId", "subtotal", "discount",
                    "tip", "tax", "total", "paymentMethod", "status", "billNumber", "updatedAt");
            case "staff" -> List.of("id", "name", "position", "active", "updatedAt");
            default -> List.of("id", "name", "description", "durationMinutes", "price", "active", "updatedAt");
        };
    }
}
