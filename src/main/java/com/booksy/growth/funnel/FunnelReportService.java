package com.booksy.growth.funnel;

import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * The funnel report for the back office: client steps from funnel_events, server steps counted from
 * their own tables (users, email_otp_codes, businesses, staff_invites, appointments), per Baku day.
 * Counts only, never a person. Test accounts and grandfathered approvals are left out.
 *
 * <p>The app / source filters apply to the client steps only: a server step (a sign-up, a salon)
 * has no anonId to tie it to an app or a campaign, so it is always the whole platform.
 */
@Service
public class FunnelReportService {

    public static final ZoneId ZONE = ZoneId.of("Asia/Baku");
    static final int MAX_DAYS = 366;

    /** The Baku calendar day of a UTC timestamp column. */
    private static String day(String col) {
        return "((" + col + " AT TIME ZONE 'UTC') AT TIME ZONE 'Asia/Baku')::date";
    }

    /** Customer-made bookings only: a salon's own entries, admin fixes and imports are not "received". */
    private static final String CUSTOMER_SOURCES = "('web', 'web_marketplace', 'web_link', 'qr', 'api', 'widget', 'app_ios', 'app_android')";

    /** Each server step as rows of (ts, k): the moment it happened and the thing it happened to. */
    static final Map<String, String> SERVER_SQL = new LinkedHashMap<>();

    static {
        SERVER_SQL.put("signup_created", "SELECT u.created_at AS ts, u.id AS k FROM users u "
                + "WHERE u.role = 'BUSINESS_OWNER' AND NOT COALESCE(u.is_test, FALSE) "
                + "AND NOT EXISTS (SELECT 1 FROM assisted_salons x WHERE x.owner_user_id = u.id)");
        SERVER_SQL.put("email_code_sent", "SELECT c.created_at AS ts, c.user_id AS k FROM email_otp_codes c "
                + "JOIN users u ON u.id = c.user_id WHERE c.purpose = 'SIGNUP_VERIFY' "
                + "AND u.role = 'BUSINESS_OWNER' AND NOT COALESCE(u.is_test, FALSE)");
        SERVER_SQL.put("email_verified", "SELECT c.consumed_at AS ts, c.user_id AS k FROM email_otp_codes c "
                + "JOIN users u ON u.id = c.user_id WHERE c.purpose = 'SIGNUP_VERIFY' AND c.consumed_at IS NOT NULL "
                + "AND u.role = 'BUSINESS_OWNER' AND NOT COALESCE(u.is_test, FALSE)");
        SERVER_SQL.put("business_created", "SELECT b.created_at AS ts, b.id AS k FROM businesses b "
                + "WHERE NOT COALESCE(b.is_test, FALSE) "
                + "AND NOT EXISTS (SELECT 1 FROM assisted_salons x WHERE x.business_id = b.id)");
        SERVER_SQL.put("application_approved", "SELECT b.approved_at AS ts, b.id AS k FROM businesses b "
                + "WHERE b.approval_status = 'APPROVED' AND b.approved_at IS NOT NULL "
                + "AND COALESCE(b.approved_by, '') NOT LIKE 'grandfathered%' AND NOT COALESCE(b.is_test, FALSE) "
                + "AND NOT EXISTS (SELECT 1 FROM assisted_salons x WHERE x.business_id = b.id)");
        SERVER_SQL.put("application_rejected", "SELECT b.rejected_at AS ts, b.id AS k FROM businesses b "
                + "WHERE b.approval_status = 'REJECTED' AND b.rejected_at IS NOT NULL AND NOT COALESCE(b.is_test, FALSE)");
        // The team built these salons for the owner (assisted onboarding), so they sit beside the self-serve steps.
        SERVER_SQL.put("assisted_created", "SELECT a.created_at AS ts, a.business_id AS k FROM assisted_salons a "
                + "JOIN businesses b ON b.id = a.business_id WHERE NOT COALESCE(b.is_test, FALSE)");
        SERVER_SQL.put("assisted_claimed", "SELECT a.claimed_at AS ts, a.business_id AS k FROM assisted_salons a "
                + "JOIN businesses b ON b.id = a.business_id WHERE a.claimed_at IS NOT NULL AND NOT COALESCE(b.is_test, FALSE)");
        SERVER_SQL.put("first_staff_invited", "SELECT MIN(si.created_at) AS ts, si.business_id AS k "
                + "FROM staff_invites si JOIN businesses b ON b.id = si.business_id "
                + "WHERE NOT COALESCE(b.is_test, FALSE) GROUP BY si.business_id");
        SERVER_SQL.put("first_booking_received", "SELECT MIN(a.created_at) AS ts, a.business_id AS k "
                + "FROM appointments a JOIN businesses b ON b.id = a.business_id "
                + "WHERE NOT COALESCE(b.is_test, FALSE) AND a.booking_source IN " + CUSTOMER_SOURCES
                + " GROUP BY a.business_id");
    }

    private final JdbcTemplate jdbc;

    public FunnelReportService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Per step: total events, unique (anonIds / entities), and per day unique. */
    private record Counts(long count, long unique, Map<LocalDate, Long> daily) {}

    public Map<String, Object> report(LocalDate from, LocalDate to, String app, String source) {
        return report(from, to, app, source, null, true);
    }

    /**
     * {@code origin}: GOOGLE | APPLE | OTHER | TEST | UNKNOWN (rows from before the label existed), or null for all.
     * With no origin chosen and {@code includeTest} false, Google, Apple and TEST traffic is left out.
     */
    public Map<String, Object> report(LocalDate from, LocalDate to, String app, String source, String origin,
            boolean includeTest) {
        LocalDate today = LocalDate.now(ZONE);
        if (to == null) to = today;
        if (from == null) from = to.minusDays(6);
        if (from.isAfter(to)) throw new IllegalArgumentException("from is after to");
        if (from.plusDays(MAX_DAYS).isBefore(to)) throw new IllegalArgumentException("range is longer than " + MAX_DAYS + " days");
        String appF = blankToNull(app);
        String sourceF = blankToNull(source);
        if (appF != null && !FunnelSteps.APPS.contains(appF)) throw new IllegalArgumentException("unknown app");
        String originF = FunnelDeviceService.origin(origin);

        Timestamp start = utc(from);
        Timestamp end = utc(to.plusDays(1));
        Map<String, Counts> counts = new HashMap<>(clientCounts(start, end, appF, sourceF, originF, includeTest));
        SERVER_SQL.forEach((key, sql) -> counts.put(key, serverCounts(sql, start, end)));

        List<Map<String, Object>> steps = new ArrayList<>();
        Long prevMain = null;
        for (FunnelSteps.Step s : FunnelSteps.ALL) {
            Counts c = counts.getOrDefault(s.key(), new Counts(0, 0, Map.of()));
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("key", s.key());
            row.put("kind", s.kind().name().toLowerCase());
            row.put("main", s.main());
            row.put("count", c.count());
            row.put("unique", c.unique());
            Double conv = null;
            if (s.main()) {
                if (prevMain != null && prevMain > 0) conv = Math.round(c.unique() * 1000.0 / prevMain) / 10.0;
                if (c.unique() > 0) prevMain = c.unique();
            }
            row.put("conversionPct", conv);
            row.put("dropOffPct", conv == null ? null : Math.round((100.0 - conv) * 10) / 10.0);
            steps.add(row);
        }

        List<Map<String, Object>> daily = new ArrayList<>();
        for (LocalDate d = from; !d.isAfter(to); d = d.plusDays(1)) {
            Map<String, Long> perStep = new LinkedHashMap<>();
            for (FunnelSteps.Step s : FunnelSteps.ALL) {
                Counts c = counts.get(s.key());
                perStep.put(s.key(), c == null ? 0L : c.daily().getOrDefault(d, 0L));
            }
            Map<String, Object> day = new LinkedHashMap<>();
            day.put("date", d.toString());
            day.put("steps", perStep);
            daily.add(day);
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("from", from.toString());
        out.put("to", to.toString());
        out.put("timezone", ZONE.getId());
        out.put("app", appF);
        out.put("source", sourceF);
        out.put("origin", originF);
        out.put("includeTest", includeTest);
        out.put("serverStepsFiltered", false);
        out.put("steps", steps);
        out.put("daily", daily);
        out.put("sources", sources(start, end));
        return out;
    }

    private Map<String, Counts> clientCounts(Timestamp start, Timestamp end, String app, String source,
            String origin, boolean includeTest) {
        // The customer site has its own report (CustomerFunnelReportService): its events never count here.
        StringBuilder where = new StringBuilder("created_at >= ? AND created_at < ? AND app NOT IN " + FunnelSteps.CUSTOMER_APPS_SQL);
        List<Object> args = new ArrayList<>(List.of(start, end));
        if (app != null) {
            where.append(" AND app = ?");
            args.add(app);
        }
        if (source != null) {
            where.append(" AND (source = ? OR utm_source = ?)");
            args.add(source);
            args.add(source);
        }
        where.append(FunnelDeviceService.originSql(origin, includeTest));
        String sql = "SELECT event, d, GROUPING(d) AS total, COUNT(*) AS c, COUNT(DISTINCT anon_id) AS u FROM ("
                + "SELECT event, anon_id, " + day("created_at") + " AS d FROM funnel_events WHERE " + where
                + ") x GROUP BY GROUPING SETS ((event, d), (event))";
        Map<String, Long[]> totals = new HashMap<>();
        Map<String, Map<LocalDate, Long>> days = new HashMap<>();
        jdbc.query(sql, rs -> {
            String ev = rs.getString("event");
            if (rs.getInt("total") == 1) {
                totals.put(ev, new Long[] {rs.getLong("c"), rs.getLong("u")});
            } else {
                days.computeIfAbsent(ev, k -> new TreeMap<>()).put(rs.getDate("d").toLocalDate(), rs.getLong("u"));
            }
        }, args.toArray());
        Map<String, Counts> out = new HashMap<>();
        totals.forEach((ev, t) -> out.put(ev, new Counts(t[0], t[1], days.getOrDefault(ev, Map.of()))));
        return out;
    }

    Counts serverCounts(String inner, Timestamp start, Timestamp end) {
        String sql = "SELECT d, GROUPING(d) AS total, COUNT(*) AS c, COUNT(DISTINCT k) AS u FROM ("
                + "SELECT " + day("ts") + " AS d, k FROM (" + inner + ") t WHERE ts >= ? AND ts < ?"
                + ") x GROUP BY GROUPING SETS ((d), ())";
        long[] total = {0, 0};
        Map<LocalDate, Long> days = new TreeMap<>();
        jdbc.query(sql, rs -> {
            if (rs.getInt("total") == 1) {
                total[0] = rs.getLong("c");
                total[1] = rs.getLong("u");
            } else {
                days.put(rs.getDate("d").toLocalDate(), rs.getLong("u"));
            }
        }, start, end);
        return new Counts(total[0], total[1], days);
    }

    private List<String> sources(Timestamp start, Timestamp end) {
        return jdbc.queryForList("SELECT s FROM (SELECT COALESCE(utm_source, source) AS s FROM funnel_events "
                + "WHERE created_at >= ? AND created_at < ? AND app NOT IN " + FunnelSteps.CUSTOMER_APPS_SQL + ") x WHERE s IS NOT NULL GROUP BY s ORDER BY COUNT(*) DESC, s "
                + "LIMIT 50", String.class, start, end);
    }

    private static Timestamp utc(LocalDate bakuDay) {
        return Timestamp.valueOf(bakuDay.atStartOfDay(ZONE).withZoneSameInstant(ZoneOffset.UTC).toLocalDateTime());
    }

    private static String blankToNull(String v) {
        return v == null || v.isBlank() ? null : v.trim().toLowerCase();
    }
}
