package com.booksy.platform.analytics.v2.b;

import java.sql.Timestamp;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

/**
 * Shared plumbing of the B analytics endpoints: window parsing, the common envelope
 * {from,to,timezone,definition,data,previous?,notes}, a 60 s cache per (endpoint, params) and small SQL/series helpers.
 */
@Component
public class AnalyticsBKit {

    static final long TTL_MS = 60_000;

    /** One panel's computation for one window. */
    @FunctionalInterface
    public interface Part {
        Map<String, Object> run(AnalyticsBCtx c);
    }

    private record Cached(long at, Object value) {}

    private final JdbcTemplate jdbc;
    private final Map<String, Cached> cache = new ConcurrentHashMap<>();

    public AnalyticsBKit(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public JdbcTemplate jdbc() {
        return jdbc;
    }

    public Map<String, Object> respond(String key, AnalyticsBQuery q, String definition, Part part) {
        AnalyticsBWindow w;
        try {
            w = AnalyticsBWindow.of(q.range(), q.from(), q.to(), LocalDate.now(AnalyticsBWindow.ZONE));
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Tarix aralığı yanlışdır: " + e.getMessage());
        }
        boolean compare = q.cmp() && !"all".equals(q.range());
        String ck = key + "|" + w + "|" + q.test() + "|" + compare + "|" + q.grain();
        long now = System.currentTimeMillis();
        Cached c = cache.get(ck);
        if (c != null && now - c.at() < TTL_MS) {
            @SuppressWarnings("unchecked")
            Map<String, Object> hit = (Map<String, Object>) c.value();
            return hit;
        }
        AnalyticsBCtx ctx = AnalyticsBCtx.of(w, q.test(), q.grain());
        Map<String, Object> data = part.run(ctx);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("from", w.from().toString());
        out.put("to", w.to().toString());
        out.put("timezone", "Asia/Baku");
        out.put("definition", definition);
        out.put("data", data);
        if (compare) out.put("previous", part.run(ctx.forWindow(w.previous())));
        if (!ctx.notes().isEmpty()) out.put("notes", ctx.notes());
        if (cache.size() > 300) cache.clear();
        cache.put(ck, new Cached(now, out));
        return out;
    }

    // ----- SQL fragments -----

    /** Baku calendar day of a UTC timestamp column. */
    public static String day(String col) {
        return "((" + col + " AT TIME ZONE 'UTC') AT TIME ZONE 'Asia/Baku')::date";
    }

    /** Bucket start (day or Monday of the week) of a date expression. */
    public static String bucket(String dayExpr, String grain) {
        return "week".equals(grain) ? "date_trunc('week', " + dayExpr + ")::date" : dayExpr;
    }

    /** " AND (? OR NOT COALESCE(alias.is_test, FALSE))": real salons unless includeTest; pass c.test() once. */
    public static String realBiz(String alias) {
        return " AND (? OR NOT COALESCE(" + alias + ".is_test, FALSE))";
    }

    // ----- query helpers -----

    public static long n(Object o) {
        return o == null ? 0 : ((Number) o).longValue();
    }

    public static double d(Object o) {
        return o == null ? 0 : ((Number) o).doubleValue();
    }

    /** Money rounded to 2 decimals. */
    public static double money(Object o) {
        return Math.round(d(o) * 100.0) / 100.0;
    }

    public List<Map<String, Object>> rows(String sql, Object... args) {
        return jdbc.queryForList(sql, args);
    }

    /** [{key,count}] from a query returning columns k and c. */
    public List<Map<String, Object>> keyCounts(String sql, Object... args) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : jdbc.queryForList(sql, args)) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("key", r.get("k") == null ? "?" : r.get("k").toString());
            m.put("count", n(r.get("c")));
            out.add(m);
        }
        return out;
    }

    /**
     * A filled series: one row per bucket of the window. The SQL must return column {@code t} (a date, the bucket start)
     * and the named value columns; buckets without rows get 0 for every {@code zeroCols} column. Value columns keep
     * their names (BigDecimal money is rounded to 2 decimals); the first column is also exposed as {@code v}.
     */
    public List<Map<String, Object>> series(AnalyticsBCtx c, String sql, Object[] args, String... cols) {
        Map<LocalDate, Map<String, Object>> byT = new LinkedHashMap<>();
        jdbc.query(sql, rs -> {
            Map<String, Object> m = new LinkedHashMap<>();
            for (String col : cols) {
                Object o = rs.getObject(col);
                m.put(col, o instanceof java.math.BigDecimal bd ? (Object) money(bd) : o instanceof Number num && !(o instanceof Double) ? (Object) num.longValue() : o);
            }
            byT.put(rs.getDate("t").toLocalDate(), m);
        }, args);
        List<Map<String, Object>> out = new ArrayList<>();
        for (LocalDate t : c.w().buckets(c.grain())) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("t", t.toString());
            Map<String, Object> src = byT.get(t);
            row.put("v", src == null ? 0 : src.get(cols[0]));
            for (String col : cols) row.put(col, src == null ? 0 : src.get(col));
            out.add(row);
        }
        return out;
    }

    /**
     * Live salons right now (same rule as /analytics/salons.live): approved, not suspended, and category, an active
     * visible service, an active visible staff member, an enabled working day and online booking all present.
     */
    public long liveSalons(boolean includeTest) {
        Long v = jdbc.queryForObject("SELECT COUNT(*) FROM businesses b WHERE b.suspended_at IS NULL AND b.approval_status = 'APPROVED' "
                + "AND b.category IS NOT NULL AND btrim(b.category) <> '' AND COALESCE(b.online_booking_enabled, FALSE) "
                + "AND EXISTS (SELECT 1 FROM services s WHERE s.business_id = b.id AND s.is_active) "
                + "AND EXISTS (SELECT 1 FROM staff st WHERE st.business_id = b.id AND st.is_active AND st.visible) "
                + "AND EXISTS (SELECT 1 FROM business_hours h WHERE h.business_id = b.id AND h.is_enabled)"
                + realBiz("b"), Long.class, includeTest);
        return v == null ? 0 : v;
    }

    public static Map<String, Object> map(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) m.put((String) kv[i], kv[i + 1]);
        return m;
    }

    public static Timestamp[] bounds(AnalyticsBWindow w) {
        return new Timestamp[] {w.start(), w.end()};
    }
}
