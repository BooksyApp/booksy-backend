package com.booksy.growth.funnel;

import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The funnel per device for the back office: one row per anonymous anon_id with its ordered steps.
 * An e-mail appears only when funnel_events.user_id links the device to an account; anonymous devices
 * never get one. The 500 most recently active devices of the range are returned.
 */
@Service
public class FunnelDeviceService {

    static final int MAX_DEVICES = 500;
    private static final Set<String> ORIGINS = Set.of("GOOGLE", "APPLE", "OTHER", "TEST", "UNKNOWN");

    private final JdbcTemplate jdbc;

    public FunnelDeviceService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Normalised origin filter, or null for none. */
    static String origin(String raw) {
        if (raw == null || raw.isBlank()) return null;
        String o = raw.trim().toUpperCase();
        if (!ORIGINS.contains(o)) throw new IllegalArgumentException("unknown origin");
        return o;
    }

    /** SQL tail (leading " AND ...") for the origin filter; no bind parameters. */
    static String originSql(String origin, boolean includeTest) {
        if (origin != null) {
            return "UNKNOWN".equals(origin) ? " AND origin IS NULL" : " AND origin = '" + origin + "'";
        }
        return includeTest ? "" : " AND (origin IS NULL OR origin NOT IN ('GOOGLE', 'APPLE', 'TEST'))";
    }

    /** "This is my device": every funnel event of these anonymous ids becomes origin TEST (hidden from real numbers). */
    @Transactional
    public int markMine(String actor, List<String> anonIds) {
        if (anonIds == null || anonIds.isEmpty()) throw new IllegalArgumentException("Cihaz siyahısı boşdur");
        if (anonIds.size() > 50) throw new IllegalArgumentException("Ən çox 50 cihaz");
        java.util.List<java.util.UUID> ids = new ArrayList<>();
        for (String a : anonIds) {
            try {
                ids.add(java.util.UUID.fromString(a == null ? "" : a.trim()));
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("Cihaz identifikatoru yanlışdır");
            }
        }
        java.util.UUID[] arr = ids.stream().distinct().toArray(java.util.UUID[]::new);
        Integer n = jdbc.query("SELECT COUNT(DISTINCT anon_id) FROM funnel_events WHERE anon_id = ANY (?)",
                ps -> ps.setArray(1, ps.getConnection().createArrayOf("uuid", arr)),
                rs -> rs.next() ? rs.getInt(1) : 0);
        jdbc.update("UPDATE funnel_events SET origin = 'TEST' WHERE anon_id = ANY (?) AND origin IS DISTINCT FROM 'TEST'",
                ps -> ps.setArray(1, ps.getConnection().createArrayOf("uuid", arr)));
        String target = ids.stream().limit(3).map(java.util.UUID::toString).collect(java.util.stream.Collectors.joining(","));
        jdbc.update("INSERT INTO admin_audit (actor_email, action, target_type, target_id, detail) VALUES (?, ?, ?, ?, ?)",
                actor, "FUNNEL_DEVICES_MARK_MINE", "funnel_device", target.length() > 64 ? target.substring(0, 64) : target,
                (n == null ? 0 : n) + " cihaz test kimi işarələndi");
        return n == null ? 0 : n;
    }

    private record Ev(String anon, String event, String app, String version, String origin, String email, LocalDateTime at) {}

    public Map<String, Object> devices(LocalDate from, LocalDate to, String app, String origin, boolean includeTest) {
        LocalDate today = LocalDate.now(FunnelReportService.ZONE);
        if (to == null) to = today;
        if (from == null) from = to.minusDays(6);
        if (from.isAfter(to)) throw new IllegalArgumentException("from is after to");
        if (from.plusDays(FunnelReportService.MAX_DAYS).isBefore(to)) throw new IllegalArgumentException("range too long");
        String appF = app == null || app.isBlank() ? null : app.trim().toLowerCase();
        if (appF != null && !FunnelSteps.APPS.contains(appF)) throw new IllegalArgumentException("unknown app");
        String originF = origin(origin);

        Timestamp start = utc(from);
        Timestamp end = utc(to.plusDays(1));
        StringBuilder where = new StringBuilder("e.created_at >= ? AND e.created_at < ? AND e.app NOT IN " + FunnelSteps.CUSTOMER_APPS_SQL);
        List<Object> args = new ArrayList<>(List.of(start, end));
        if (appF != null) {
            where.append(" AND e.app = ?");
            args.add(appF);
        }
        where.append(originSql(originF, includeTest).replace("origin", "e.origin"));
        args.add(MAX_DEVICES);

        List<Ev> rows = jdbc.query("SELECT e.anon_id::text AS anon, e.event, e.app, e.app_version, e.origin, u.email, e.created_at "
                + "FROM funnel_events e LEFT JOIN users u ON u.id = e.user_id WHERE e.anon_id IN ("
                + "SELECT anon_id FROM funnel_events e WHERE " + where
                + " GROUP BY anon_id ORDER BY MAX(e.created_at) DESC LIMIT ?) AND e.created_at >= ? AND e.created_at < ? "
                + "ORDER BY e.anon_id, e.created_at, e.id",
                (rs, i) -> new Ev(rs.getString("anon"), rs.getString("event"), rs.getString("app"),
                        rs.getString("app_version"), rs.getString("origin"), rs.getString("email"),
                        rs.getObject("created_at", LocalDateTime.class)),
                concat(args, start, end));

        Map<String, List<Ev>> byDevice = new LinkedHashMap<>();
        for (Ev e : rows) byDevice.computeIfAbsent(e.anon(), k -> new ArrayList<>()).add(e);
        List<Map<String, Object>> devices = new ArrayList<>();
        for (List<Ev> evs : byDevice.values()) {
            Ev last = evs.get(evs.size() - 1);
            String email = null;
            String origin2 = null;
            String ver = null;
            for (Ev e : evs) {
                if (e.email() != null) email = e.email();
                if (e.origin() != null) origin2 = e.origin();
                if (e.version() != null) ver = e.version();
            }
            List<Map<String, Object>> steps = new ArrayList<>();
            for (Ev e : evs) {
                Map<String, Object> s = new LinkedHashMap<>();
                s.put("step", e.event());
                s.put("at", iso(e.at()));
                steps.add(s);
            }
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("anonId", last.anon());
            d.put("app", last.app());
            d.put("version", ver);
            d.put("origin", origin2);
            d.put("firstSeen", iso(evs.get(0).at()));
            d.put("lastSeen", iso(last.at()));
            d.put("steps", steps);
            d.put("outcome", outcome(evs, email != null));
            d.put("email", email);
            devices.add(d);
        }
        devices.sort((a, b) -> ((String) b.get("lastSeen")).compareTo((String) a.get("lastSeen")));

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("from", from.toString());
        out.put("to", to.toString());
        out.put("app", appF);
        out.put("origin", originF);
        out.put("includeTest", includeTest);
        out.put("limit", MAX_DEVICES);
        out.put("devices", devices);
        return out;
    }

    /** signed_up | login_failed | left | demo_only. */
    static String outcome(List<Ev> evs, boolean linked) {
        boolean submitted = linked, failed = false, demo = false;
        for (Ev e : evs) {
            switch (e.event()) {
                case "register_form_submitted" -> submitted = true;
                case "login_failed_shown" -> failed = true;
                case "welcome_demo_tap" -> demo = true;
                default -> { }
            }
        }
        if (submitted) return "signed_up";
        if (failed) return "login_failed";
        if (demo) return "demo_only";
        return "left";
    }

    private static Object[] concat(List<Object> a, Object... more) {
        List<Object> all = new ArrayList<>(a);
        all.addAll(List.of(more));
        return all.toArray();
    }

    private static String iso(LocalDateTime t) {
        return t.toInstant(ZoneOffset.UTC).toString();
    }

    private static Timestamp utc(LocalDate bakuDay) {
        return Timestamp.valueOf(bakuDay.atStartOfDay(FunnelReportService.ZONE).withZoneSameInstant(ZoneOffset.UTC).toLocalDateTime());
    }
}
