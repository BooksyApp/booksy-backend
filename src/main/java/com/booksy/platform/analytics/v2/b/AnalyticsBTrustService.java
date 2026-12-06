package com.booksy.platform.analytics.v2.b;

import static com.booksy.platform.analytics.v2.b.AnalyticsBKit.bucket;
import static com.booksy.platform.analytics.v2.b.AnalyticsBKit.d;
import static com.booksy.platform.analytics.v2.b.AnalyticsBKit.day;
import static com.booksy.platform.analytics.v2.b.AnalyticsBKit.map;
import static com.booksy.platform.analytics.v2.b.AnalyticsBKit.n;
import static com.booksy.platform.analytics.v2.b.AnalyticsBKit.realBiz;

import java.sql.Timestamp;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.springframework.stereotype.Service;

import com.booksy.platform.analytics.v2.V2Window;

/** Quality and trust panels (domain 6): ratings, replies, moderation SLA (Apple 24 h rule), blocks, risk, security. */
@Service
public class AnalyticsBTrustService {

    static final double[] REPORT_EDGES = {6, 24, 48};
    static final String[] REPORT_LABELS = {"lt6h", "h6_24", "h24_48", "gt48h"};
    static final double[] REVIEW_AGE_EDGES = {24, 72, 168, 336};
    static final String[] REVIEW_AGE_LABELS = {"lt1d", "d1_3", "d3_7", "d7_14", "gt14d"};
    private static final String VISIBLE = "FROM reviews rv JOIN businesses b ON b.id = rv.business_id WHERE rv.rating BETWEEN 1 AND 5 AND NOT rv.hidden "
            + "AND rv.created_at >= ? AND rv.created_at < ?";

    private final AnalyticsBKit kit;

    public AnalyticsBTrustService(AnalyticsBKit kit) {
        this.kit = kit;
    }

    // ----- ratings -----

    public Map<String, Object> ratings(AnalyticsBCtx c) {
        var w = c.w();
        Map<String, Object> r = kit.jdbc().queryForMap("SELECT COUNT(*) AS cnt, COALESCE(SUM(rv.rating), 0) AS s, "
                + "COUNT(*) FILTER (WHERE rv.rating = 1) AS d1, COUNT(*) FILTER (WHERE rv.rating = 2) AS d2, COUNT(*) FILTER (WHERE rv.rating = 3) AS d3, "
                + "COUNT(*) FILTER (WHERE rv.rating = 4) AS d4, COUNT(*) FILTER (WHERE rv.rating = 5) AS d5, "
                + "COUNT(*) FILTER (WHERE rv.appointment_id IS NOT NULL) AS linked, "
                + "COUNT(*) FILTER (WHERE EXISTS (SELECT 1 FROM review_photos p WHERE p.review_id = rv.id)) AS photos "
                + VISIBLE + realBiz("b"), w.start(), w.end(), c.test());
        long cnt = n(r.get("cnt"));
        Map<String, Object> dist = new LinkedHashMap<>();
        for (int i = 1; i <= 5; i++) dist.put(String.valueOf(i), n(r.get("d" + i)));
        List<Map<String, Object>> trend = kit.series(c, "SELECT " + bucket(day("rv.created_at"), c.grain()) + " AS t, ROUND(AVG(rv.rating), 2) AS v, COUNT(*) AS n " + VISIBLE
                + realBiz("b") + " GROUP BY 1", new Object[] {w.start(), w.end(), c.test()}, "v", "n");
        for (Map<String, Object> row : trend) if (n(row.get("n")) == 0) row.put("v", null);
        List<Map<String, Object>> velocity = new ArrayList<>();
        for (Map<String, Object> row : trend) velocity.add(map("t", row.get("t"), "v", row.get("n")));
        Long completed = kit.jdbc().queryForObject("SELECT COUNT(*) FROM appointments a JOIN businesses b ON b.id = a.business_id WHERE a.appointment_date >= ? AND a.appointment_date <= ? "
                + "AND (a.status = 'COMPLETED' OR (a.status = 'CONFIRMED' AND (a.appointment_date + a.end_time) < (now() AT TIME ZONE 'Asia/Baku')))" + realBiz("b"),
                Long.class, java.sql.Date.valueOf(w.from()), java.sql.Date.valueOf(w.to()), c.test());
        Long hidden = kit.jdbc().queryForObject("SELECT COUNT(*) FROM reviews rv JOIN businesses b ON b.id = rv.business_id WHERE rv.hidden AND rv.created_at >= ? AND rv.created_at < ?" + realBiz("b"),
                Long.class, w.start(), w.end(), c.test());
        return map("avg", cnt == 0 ? null : Math.round(d(r.get("s")) * 100.0 / cnt) / 100.0, "count", cnt, "dist", dist, "trend", trend, "velocity", velocity,
                "reviewRate", AnalyticsBStats.rate(n(r.get("linked")), completed == null ? 0 : completed), "hidden", hidden == null ? 0 : hidden,
                "photoShare", AnalyticsBStats.rate(n(r.get("photos")), cnt));
    }

    // ----- replies -----

    public Map<String, Object> replies(AnalyticsBCtx c) {
        var w = c.w();
        List<Double> hours = new ArrayList<>();
        long replied = 0;
        long total = 0;
        for (Map<String, Object> r : kit.rows("SELECT rv.created_at, rv.replied_at " + VISIBLE + realBiz("b") + " LIMIT 20000", w.start(), w.end(), c.test())) {
            total++;
            Timestamp rep = (Timestamp) r.get("replied_at");
            if (rep != null) {
                replied++;
                hours.add(Math.max(0, (rep.getTime() - ((Timestamp) r.get("created_at")).getTime()) / 3_600_000.0));
            }
        }
        List<Double> ages = new ArrayList<>();
        for (Map<String, Object> r : kit.rows("SELECT EXTRACT(EPOCH FROM (now() - rv.created_at)) / 3600.0 AS h FROM reviews rv JOIN businesses b ON b.id = rv.business_id "
                + "WHERE rv.rating BETWEEN 1 AND 5 AND NOT rv.hidden AND (rv.reply IS NULL OR btrim(rv.reply) = '')" + realBiz("b") + " LIMIT 20000", c.test())) {
            ages.add(d(r.get("h")));
        }
        return map("unanswered", ages.size(), "repliedShare", AnalyticsBStats.rate(replied, total), "medianReplyHours", AnalyticsBStats.median(hours),
                "p90ReplyHours", AnalyticsBStats.percentile(hours, 90), "n", replied, "unansweredAging", AnalyticsBStats.histogram(ages, REVIEW_AGE_EDGES, REVIEW_AGE_LABELS));
    }

    // ----- moderation SLA -----

    record Report(Timestamp createdAt, Timestamp resolvedAt, boolean open) {}

    private List<Report> reports(String source, V2Window w) {
        String sql = switch (source) {
            case "content" -> "SELECT created_at, resolved_at, (status = 'OPEN') AS open FROM content_reports WHERE (status = 'OPEN' OR (created_at >= ? AND created_at < ?))";
            case "review" -> "SELECT created_at, resolved_at, (status <> 'CLOSED') AS open FROM review_reports WHERE (status <> 'CLOSED' OR (created_at >= ? AND created_at < ?))";
            default -> "SELECT created_at, resolved_at, (resolved_at IS NULL) AS open FROM look_reports WHERE (resolved_at IS NULL OR (created_at >= ? AND created_at < ?))";
        };
        List<Report> out = new ArrayList<>();
        for (Map<String, Object> r : kit.rows(sql + " ORDER BY created_at DESC LIMIT 20000", w.start(), w.end())) {
            out.add(new Report((Timestamp) r.get("created_at"), (Timestamp) r.get("resolved_at"), Boolean.TRUE.equals(r.get("open"))));
        }
        return out;
    }

    /** Pure SLA numbers of a list of reports at "now" (also used by tests). */
    static Map<String, Object> slaOf(String source, List<Report> rows, V2Window w, long nowMs) {
        List<Double> openAges = new ArrayList<>();
        List<Double> resolvedHours = new ArrayList<>();
        long breachedOpen = 0;
        long within = 0;
        long resolved = 0;
        long lateResolved = 0;
        for (Report r : rows) {
            boolean inWindow = !r.createdAt().before(w.start()) && r.createdAt().before(w.end());
            double ageH = (nowMs - r.createdAt().getTime()) / 3_600_000.0;
            if (r.open()) {
                openAges.add(Math.max(0, ageH));
                if (ageH > 24) breachedOpen++;
            } else if (inWindow && r.resolvedAt() != null) {
                double h = Math.max(0, (r.resolvedAt().getTime() - r.createdAt().getTime()) / 3_600_000.0);
                resolvedHours.add(h);
                resolved++;
                if (h <= 24) within++;
                else lateResolved++;
            }
        }
        Double oldest = openAges.isEmpty() ? null : AnalyticsBStats.round1(openAges.stream().mapToDouble(Double::doubleValue).max().orElse(0));
        Map<String, Object> m = new LinkedHashMap<>();
        if (source != null) m.put("source", source);
        m.put("open", openAges.size());
        m.put("oldestHours", oldest);
        m.put("aging", AnalyticsBStats.histogram(openAges, REPORT_EDGES, REPORT_LABELS));
        m.put("breachedOpen", breachedOpen);
        m.put("resolved", resolved);
        m.put("within24h", within);
        m.put("lateResolved", lateResolved);
        m.put("slaRate", AnalyticsBStats.rate(within, resolved + breachedOpen));
        m.put("medianHours", AnalyticsBStats.median(resolvedHours));
        m.put("p90Hours", AnalyticsBStats.percentile(resolvedHours, 90));
        m.put("n", resolved + openAges.size());
        return m;
    }

    public Map<String, Object> moderationSla(AnalyticsBCtx c) {
        var w = c.w();
        long now = System.currentTimeMillis();
        List<Map<String, Object>> sources = new ArrayList<>();
        List<Report> all = new ArrayList<>();
        Map<LocalDate, long[]> series = new TreeMap<>();
        for (LocalDate t : w.buckets()) series.put(t, new long[3]);
        for (String s : new String[] {"content", "review", "look"}) {
            List<Report> rows = reports(s, w);
            sources.add(slaOf(s, rows, w, now));
            all.addAll(rows);
            for (Report r : rows) {
                boolean inWindow = !r.createdAt().before(w.start()) && r.createdAt().before(w.end());
                if (inWindow) {
                    long[] a = series.get(c.bucketOf(r.createdAt()));
                    if (a != null) {
                        a[0]++;
                        boolean late = r.open() ? (now - r.createdAt().getTime()) / 3_600_000.0 > 24
                                : r.resolvedAt() != null && (r.resolvedAt().getTime() - r.createdAt().getTime()) / 3_600_000.0 > 24;
                        if (late) a[2]++;
                    }
                }
                if (!r.open() && r.resolvedAt() != null && !r.resolvedAt().before(w.start()) && r.resolvedAt().before(w.end())) {
                    long[] a = series.get(c.bucketOf(r.resolvedAt()));
                    if (a != null) a[1]++;
                }
            }
        }
        Map<String, Object> total = slaOf(null, all, w, now);
        List<Map<String, Object>> ser = new ArrayList<>();
        for (var e : series.entrySet()) ser.add(map("t", e.getKey().toString(), "created", e.getValue()[0], "resolved", e.getValue()[1], "breaches", e.getValue()[2]));
        long breaches = n(total.get("breachedOpen")) + n(total.get("lateResolved"));
        c.note("look_reports and review_reports resolved dates are exact; message_reports have no status or decision and are not part of the SLA.");
        return map("sources", sources, "total", total, "appleRule", map("limitHours", 24, "breaches", breaches, "compliant", n(total.get("breachedOpen")) == 0), "series", ser);
    }

    // ----- blocks, risk, security -----

    public Map<String, Object> blocks(AnalyticsBCtx c) {
        var w = c.w();
        Long total = kit.jdbc().queryForObject("SELECT COUNT(*) FROM customer_blocks", Long.class);
        Long active = kit.jdbc().queryForObject("SELECT COUNT(*) FROM blocklist WHERE active", Long.class);
        Map<String, Object> cases = kit.jdbc().queryForMap("SELECT COUNT(*) FILTER (WHERE status IN ('OPEN', 'INVESTIGATING')) AS open FROM abuse_cases");
        List<Double> hrs = new ArrayList<>();
        for (Map<String, Object> r : kit.rows("SELECT EXTRACT(EPOCH FROM (resolved_at - opened_at)) / 3600.0 AS h FROM abuse_cases WHERE resolved_at >= ? AND resolved_at < ?", w.start(), w.end())) {
            hrs.add(Math.max(0, d(r.get("h"))));
        }
        return map("customerBlocks", map("total", total == null ? 0 : total,
                        "byTarget", kit.keyCounts("SELECT target_type AS k, COUNT(*) AS c FROM customer_blocks GROUP BY 1 ORDER BY 2 DESC")),
                "blocklist", map("active", active == null ? 0 : active, "byKind", kit.keyCounts("SELECT kind AS k, COUNT(*) AS c FROM blocklist WHERE active GROUP BY 1 ORDER BY 2 DESC")),
                "abuseCases", map("open", n(cases.get("open")), "byStatus", kit.keyCounts("SELECT status AS k, COUNT(*) AS c FROM abuse_cases GROUP BY 1 ORDER BY 2 DESC"),
                        "bySeverity", kit.keyCounts("SELECT severity AS k, COUNT(*) AS c FROM abuse_cases WHERE opened_at >= ? AND opened_at < ? GROUP BY 1 ORDER BY 2 DESC", w.start(), w.end()),
                        "bySignal", kit.keyCounts("SELECT signal AS k, COUNT(*) AS c FROM abuse_cases WHERE opened_at >= ? AND opened_at < ? GROUP BY 1 ORDER BY 2 DESC", w.start(), w.end()),
                        "medianResolveHours", AnalyticsBStats.median(hrs), "resolvedN", hrs.size()));
    }

    public Map<String, Object> risk(AnalyticsBCtx c) {
        var w = c.w();
        Map<String, Object> open = kit.jdbc().queryForMap("SELECT COUNT(*) FILTER (WHERE status IN ('OPEN', 'INVESTIGATING')) AS open FROM abuse_cases");
        List<Map<String, Object>> series = kit.series(c, "SELECT " + bucket(day("opened_at"), c.grain()) + " AS t, COUNT(*) AS v, COUNT(*) FILTER (WHERE severity = 'HIGH') AS high "
                + "FROM abuse_cases WHERE opened_at >= ? AND opened_at < ? GROUP BY 1", new Object[] {w.start(), w.end()}, "v", "high");
        c.note("The live risk queue keeps no history: this trend counts abuse cases opened per day.");
        return map("openCases", n(open.get("open")), "series", series,
                "bySignal", kit.keyCounts("SELECT signal AS k, COUNT(*) AS c FROM abuse_cases WHERE opened_at >= ? AND opened_at < ? GROUP BY 1 ORDER BY 2 DESC", w.start(), w.end()));
    }

    public Map<String, Object> security(AnalyticsBCtx c) {
        var w = c.w();
        String ev = " AND (? OR COALESCE(origin, '') <> 'TEST')";
        List<Map<String, Object>> fl = kit.series(c, "SELECT " + bucket(day("created_at"), c.grain()) + " AS t, COUNT(*) AS v FROM login_attempts WHERE created_at >= ? AND created_at < ?" + ev + " GROUP BY 1",
                new Object[] {w.start(), w.end(), c.test()}, "v");
        long failed = 0;
        for (Map<String, Object> r : fl) failed += n(r.get("v"));
        Long locked = kit.jdbc().queryForObject("SELECT COUNT(*) FROM users u WHERE u.locked_until IS NOT NULL AND u.locked_until > now() AND (? OR NOT COALESCE(u.is_test, FALSE))", Long.class, c.test());
        List<Map<String, Object>> resets = kit.series(c, "SELECT " + bucket(day("created_at"), c.grain()) + " AS t, COUNT(*) AS v FROM password_reset_tokens WHERE created_at >= ? AND created_at < ? GROUP BY 1",
                new Object[] {w.start(), w.end()}, "v");
        long resetTotal = 0;
        for (Map<String, Object> r : resets) resetTotal += n(r.get("v"));
        Long imp = kit.jdbc().queryForObject("SELECT COUNT(*) FROM admin_audit WHERE action ILIKE '%impersonat%' AND created_at >= ? AND created_at < ?", Long.class, w.start(), w.end());
        return map("failedLogins", map("total", failed, "series", fl,
                        "byReason", kit.keyCounts("SELECT COALESCE(reason, '?') AS k, COUNT(*) AS c FROM login_attempts WHERE created_at >= ? AND created_at < ?" + ev + " GROUP BY 1 ORDER BY 2 DESC LIMIT 20", w.start(), w.end(), c.test()),
                        "byApp", kit.keyCounts("SELECT COALESCE(app, '?') AS k, COUNT(*) AS c FROM login_attempts WHERE created_at >= ? AND created_at < ?" + ev + " GROUP BY 1 ORDER BY 2 DESC LIMIT 20", w.start(), w.end(), c.test())),
                "lockedNow", locked == null ? 0 : locked, "passwordResets", map("total", resetTotal, "series", resets),
                "impersonation", map("count", imp == null ? 0 : imp),
                "adminActions", kit.keyCounts("SELECT action AS k, COUNT(*) AS c FROM admin_audit WHERE created_at >= ? AND created_at < ? GROUP BY 1 ORDER BY 2 DESC LIMIT 20", w.start(), w.end()));
    }

    public Map<String, Object> riskCustomers(AnalyticsBCtx c) {
        List<Map<String, Object>> list = new ArrayList<>();
        for (Map<String, Object> r : kit.rows("SELECT u.public_id, COUNT(*) FILTER (WHERE a.status = 'CANCELLED' AND a.cancelled_by = 'CUSTOMER') AS cancelled, "
                + "COUNT(*) FILTER (WHERE a.status = 'NO_SHOW') AS no_show, COUNT(*) AS bookings "
                + "FROM users u JOIN appointments a ON lower(a.client_email) = lower(u.email) "
                + "WHERE u.role = 'CUSTOMER' AND u.deleted_at IS NULL AND (? OR NOT COALESCE(u.is_test, FALSE)) AND a.appointment_date >= (current_date - 90) "
                + "GROUP BY u.id HAVING COUNT(*) FILTER (WHERE a.status = 'CANCELLED' AND a.cancelled_by = 'CUSTOMER') >= 3 OR COUNT(*) FILTER (WHERE a.status = 'NO_SHOW') >= 2 "
                + "ORDER BY 2 DESC, 3 DESC LIMIT 50", c.test())) {
            list.add(map("userId", String.valueOf(r.get("public_id")), "cancelled", n(r.get("cancelled")), "noShow", n(r.get("no_show")), "bookings", n(r.get("bookings"))));
        }
        return map("thresholds", map("cancels", 3, "noShows", 2, "windowDays", 90), "count", list.size(), "list", list);
    }

    // ----- summary -----

    public Map<String, Object> summary(AnalyticsBCtx c) {
        Map<String, Object> rt = ratings(c);
        Map<String, Object> rp = replies(c);
        Map<String, Object> sla = moderationSla(c);
        @SuppressWarnings("unchecked")
        Map<String, Object> total = (Map<String, Object>) sla.get("total");
        Long blocked = kit.jdbc().queryForObject("SELECT COUNT(*) FROM customer_blocks", Long.class);
        @SuppressWarnings("unchecked")
        Map<String, Object> fl = (Map<String, Object>) security(c).get("failedLogins");
        Long locked = kit.jdbc().queryForObject("SELECT COUNT(*) FROM users u WHERE u.locked_until IS NOT NULL AND u.locked_until > now() AND (? OR NOT COALESCE(u.is_test, FALSE))", Long.class, c.test());
        Long cases = kit.jdbc().queryForObject("SELECT COUNT(*) FROM abuse_cases WHERE status IN ('OPEN', 'INVESTIGATING')", Long.class);
        return map("ratingAvg", rt.get("avg"), "ratingCount", rt.get("count"), "unanswered", rp.get("unanswered"), "openReports", total.get("open"),
                "slaBreachesOpen", total.get("breachedOpen"), "blockedUsers", blocked == null ? 0 : blocked, "failedLogins", fl.get("total"),
                "lockedAccounts", locked == null ? 0 : locked, "openCases", cases == null ? 0 : cases);
    }
}
