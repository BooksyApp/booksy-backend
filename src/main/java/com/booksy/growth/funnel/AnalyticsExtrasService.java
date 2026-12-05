package com.booksy.growth.funnel;

import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * Wow v2 read models: searches, device mix, sessions, most viewed salons, booking lead time and cancel reasons.
 * Everything is anonymous (no IP, e-mail, name) and real traffic only unless includeTest. Cached 60 s per
 * (endpoint, window, includeTest). Percentages are 0..100 with one decimal.
 */
@Service
public class AnalyticsExtrasService {

    static final long TTL_MS = 60_000;
    private static final String CUSTOMER_APP = AttributionSql.CUSTOMER_APP;

    private record Cached(long at, Object value) {}

    private final JdbcTemplate jdbc;
    private final Map<String, Cached> cache = new ConcurrentHashMap<>();

    public AnalyticsExtrasService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @SuppressWarnings("unchecked")
    private <T> T cached(String key, Supplier<T> load) {
        long now = System.currentTimeMillis();
        Cached c = cache.get(key);
        if (c != null && now - c.at() < TTL_MS) return (T) c.value();
        T v = load.get();
        if (cache.size() > 200) cache.clear();
        cache.put(key, new Cached(now, v));
        return v;
    }

    private static double pct(long part, long whole) {
        return whole <= 0 ? 0.0 : Math.round(part * 1000.0 / whole) / 10.0;
    }

    private static String originTail(boolean includeTest, String alias) {
        return FunnelDeviceService.originSql(null, includeTest).replace("origin", alias + "origin");
    }

    // ----- searches -----

    /** {top:[{q,count,avgResults}], noResult:[{q,count,lastAt}], total}. */
    public Map<String, Object> searches(AnalyticsRange r, boolean includeTest) {
        return cached("s|" + r + "|" + includeTest, () -> {
            Timestamp a = r.start();
            Timestamp b = r.end();
            String tail = originTail(includeTest, "");
            List<Map<String, Object>> top = jdbc.query("SELECT query_norm AS q, COUNT(*) AS c, ROUND(AVG(results)::numeric, 1) AS avg_results "
                    + "FROM search_log WHERE at >= ? AND at < ?" + tail + " GROUP BY query_norm ORDER BY c DESC, q LIMIT 20", (rs, i) -> {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("q", rs.getString("q"));
                        m.put("count", rs.getLong("c"));
                        m.put("avgResults", rs.getDouble("avg_results"));
                        return m;
                    }, a, b);
            List<Map<String, Object>> none = jdbc.query("SELECT query_norm AS q, COUNT(*) AS c, MAX(at) AS last_at "
                    + "FROM search_log WHERE at >= ? AND at < ? AND results = 0" + tail
                    + " GROUP BY query_norm ORDER BY c DESC, last_at DESC LIMIT 20", (rs, i) -> {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("q", rs.getString("q"));
                        m.put("count", rs.getLong("c"));
                        m.put("lastAt", rs.getTimestamp("last_at").toInstant().toString());
                        return m;
                    }, a, b);
            Long total = jdbc.queryForObject("SELECT COUNT(*) FROM search_log WHERE at >= ? AND at < ?" + tail, Long.class, a, b);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("top", top);
            out.put("noResult", none);
            out.put("total", total == null ? 0 : total);
            return out;
        });
    }

    // ----- device mix -----

    /** {os:[{name,share,count}], browser:[...], deviceType:[...]}: distinct browsers of the customer site, share in percent. */
    public Map<String, Object> devicesMix(AnalyticsRange r, boolean includeTest) {
        return cached("d|" + r + "|" + includeTest, () -> {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("os", mix("os", r, includeTest));
            out.put("browser", mix("browser", r, includeTest));
            out.put("deviceType", mix("device_type", r, includeTest));
            return out;
        });
    }

    private List<Map<String, Object>> mix(String col, AnalyticsRange r, boolean includeTest) {
        // one value per anonymous browser: its latest non-null one
        List<Object[]> rows = new ArrayList<>();
        jdbc.query("SELECT v, COUNT(*) AS c FROM (SELECT DISTINCT ON (anon_id) " + col + " AS v FROM funnel_events "
                + "WHERE app = '" + CUSTOMER_APP + "' AND " + col + " IS NOT NULL AND created_at >= ? AND created_at < ?"
                + originTail(includeTest, "") + " ORDER BY anon_id, created_at DESC) x GROUP BY v ORDER BY c DESC, v",
                rs -> {
                    rows.add(new Object[] {rs.getString("v"), rs.getLong("c")});
                }, r.start(), r.end());
        long total = rows.stream().mapToLong(x -> (Long) x[1]).sum();
        List<Map<String, Object>> out = new ArrayList<>();
        for (Object[] x : rows) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("name", x[0]);
            m.put("share", pct((Long) x[1], total));
            m.put("count", x[1]);
            out.add(m);
        }
        return out;
    }

    // ----- sessions -----

    private static final String PAGE_EVENTS = "('landing_view', 'search_view', 'salon_view')";

    /** {medianSeconds, pagesPerSession, bounceRate (percent of one-event sessions), longestPath:[event...], sessions}. */
    public Map<String, Object> sessions(AnalyticsRange r, boolean includeTest) {
        return cached("n|" + r + "|" + includeTest, () -> {
            String tail = originTail(includeTest, "");
            String base = "FROM funnel_events WHERE app = '" + CUSTOMER_APP + "' AND session_id IS NOT NULL AND created_at >= ? AND created_at < ?" + tail;
            Map<String, Object> out = new LinkedHashMap<>();
            jdbc.query("WITH s AS (SELECT session_id, COUNT(*) AS n, COUNT(*) FILTER (WHERE event IN " + PAGE_EVENTS + ") AS pages, "
                    + "EXTRACT(EPOCH FROM (MAX(created_at) - MIN(created_at))) AS secs " + base + " GROUP BY session_id) "
                    + "SELECT COUNT(*) AS c, COALESCE(percentile_cont(0.5) WITHIN GROUP (ORDER BY secs), 0) AS med, "
                    + "COALESCE(AVG(pages), 0) AS pages, COUNT(*) FILTER (WHERE n = 1) AS bounce FROM s", rs -> {
                        long c = rs.getLong("c");
                        out.put("sessions", c);
                        out.put("medianSeconds", Math.round(rs.getDouble("med")));
                        out.put("pagesPerSession", Math.round(rs.getDouble("pages") * 10) / 10.0);
                        out.put("bounceRate", pct(rs.getLong("bounce"), c));
                    }, r.start(), r.end());
            List<String> path = new ArrayList<>();
            List<String> sid = jdbc.queryForList("SELECT session_id::text " + base + " GROUP BY session_id ORDER BY COUNT(*) DESC, MAX(created_at) DESC LIMIT 1",
                    String.class, r.start(), r.end());
            if (!sid.isEmpty()) {
                path.addAll(jdbc.queryForList("SELECT event FROM funnel_events WHERE session_id = ?::uuid AND app = '" + CUSTOMER_APP
                        + "' ORDER BY created_at, id LIMIT 20", String.class, sid.get(0)));
            }
            out.put("longestPath", path);
            return out;
        });
    }

    // ----- most viewed salons -----

    /** [{businessId (public UUID), name, views, visitors, bookings}], most views first. */
    public List<Map<String, Object>> topSalons(AnalyticsRange r, int limit, boolean includeTest) {
        int lim = Math.max(1, Math.min(limit, 50));
        return cached("t|" + r + "|" + lim + "|" + includeTest, () -> jdbc.query(
                "SELECT b.public_id::text AS public_id, b.name AS name, COUNT(*) AS views, COUNT(DISTINCT e.anon_id) AS visitors, "
                        + "(SELECT COUNT(*) FROM appointments a WHERE a.business_id = b.id AND a.created_at >= ? AND a.created_at < ? "
                        + "AND a.booking_source IN " + CustomerFunnelReportService.CUSTOMER_SOURCES + ") AS bookings "
                        + "FROM funnel_events e JOIN businesses b ON b.public_id = e.salon_public_id "
                        + "WHERE e.event = 'salon_view' AND e.app = '" + CUSTOMER_APP + "' AND e.created_at >= ? AND e.created_at < ?"
                        + originTail(includeTest, "e.") + (includeTest ? "" : " AND NOT COALESCE(b.is_test, FALSE)")
                        + " GROUP BY b.id, b.public_id, b.name ORDER BY views DESC, b.name LIMIT ?",
                (rs, i) -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("businessId", rs.getString("public_id"));
                    m.put("name", rs.getString("name"));
                    m.put("views", rs.getLong("views"));
                    m.put("visitors", rs.getLong("visitors"));
                    m.put("bookings", rs.getLong("bookings"));
                    return m;
                }, r.start(), r.end(), r.start(), r.end(), lim));
    }

    // ----- bookings: lead time, cancel reasons, no-show -----

    /**
     * {lead:{sameDay,nextDay,week,later} (counts), leadPct:{...} (percent), total, cancel:[{reason,count}], noShowRate (percent)}.
     * Lead time = days between the booking being made and its date (Baku days; made after the date counts as sameDay),
     * customer-made bookings created in the window. cancel = bookings cancelled in the window by reason as stored
     * (NONE when no reason was given). noShowRate = NO_SHOW share of those bookings.
     */
    public Map<String, Object> bookings(AnalyticsRange r, boolean includeTest) {
        return cached("b|" + r + "|" + includeTest, () -> {
            String realBiz = includeTest ? "" : " AND NOT COALESCE(b.is_test, FALSE)";
            Map<String, Object> out = new LinkedHashMap<>();
            long[] lead = new long[5];
            jdbc.query("SELECT COUNT(*) AS total, COUNT(*) FILTER (WHERE d <= 0) AS same_day, COUNT(*) FILTER (WHERE d = 1) AS next_day, "
                    + "COUNT(*) FILTER (WHERE d BETWEEN 2 AND 7) AS week, COUNT(*) FILTER (WHERE d > 7) AS later, "
                    + "COUNT(*) FILTER (WHERE st = 'NO_SHOW') AS no_show FROM ("
                    + "SELECT (a.appointment_date - ((a.created_at AT TIME ZONE 'UTC') AT TIME ZONE 'Asia/Baku')::date) AS d, a.status AS st "
                    + "FROM appointments a JOIN businesses b ON b.id = a.business_id WHERE a.created_at >= ? AND a.created_at < ? "
                    + "AND a.booking_source IN " + CustomerFunnelReportService.CUSTOMER_SOURCES + realBiz + ") x", rs -> {
                        lead[0] = rs.getLong("total");
                        lead[1] = rs.getLong("same_day");
                        lead[2] = rs.getLong("next_day");
                        lead[3] = rs.getLong("week");
                        lead[4] = rs.getLong("later");
                        out.put("noShowRate", pct(rs.getLong("no_show"), lead[0]));
                    }, r.start(), r.end());
            Map<String, Object> counts = new LinkedHashMap<>();
            counts.put("sameDay", lead[1]);
            counts.put("nextDay", lead[2]);
            counts.put("week", lead[3]);
            counts.put("later", lead[4]);
            Map<String, Object> pcts = new LinkedHashMap<>();
            pcts.put("sameDay", pct(lead[1], lead[0]));
            pcts.put("nextDay", pct(lead[2], lead[0]));
            pcts.put("week", pct(lead[3], lead[0]));
            pcts.put("later", pct(lead[4], lead[0]));
            out.put("lead", counts);
            out.put("leadPct", pcts);
            out.put("total", lead[0]);
            out.put("cancel", jdbc.query("SELECT COALESCE(NULLIF(UPPER(a.cancellation_reason), ''), 'NONE') AS reason, COUNT(*) AS c "
                    + "FROM appointments a JOIN businesses b ON b.id = a.business_id WHERE a.status = 'CANCELLED' "
                    + "AND a.cancelled_at >= ? AND a.cancelled_at < ?" + realBiz + " GROUP BY 1 ORDER BY c DESC, 1", (rs, i) -> {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("reason", rs.getString("reason"));
                        m.put("count", rs.getLong("c"));
                        return m;
                    }, r.start(), r.end()));
            return out;
        });
    }
}
