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
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.springframework.stereotype.Service;

/** Support and operations panels (domain 7): tickets, response times, SLA, backlog, inbox, onboarding queue, testers, leads. */
@Service
public class AnalyticsBSupportService {

    static final double[] FIRST_EDGES = {15, 60, 240, 1440};
    static final String[] FIRST_LABELS = {"lt15m", "m15_60", "h1_4", "h4_24", "gt24h"};
    static final double[] RESOLVE_EDGES = {4, 24, 72, 168};
    static final String[] RESOLVE_LABELS = {"lt4h", "h4_24", "d1_3", "d3_7", "gt7d"};
    static final double[] BACKLOG_EDGES = {24, 72, 168, 336};
    static final String[] BACKLOG_LABELS = {"lt1d", "d1_3", "d3_7", "d7_14", "gt14d"};
    static final double[] INBOX_EDGES = {24, 72, 168};
    static final String[] INBOX_LABELS = {"lt1d", "d1_3", "d3_7", "gt7d"};

    private static final String REAL_T = " AND (? OR (NOT COALESCE(u.is_test, FALSE) AND NOT COALESCE(b.is_test, FALSE)))";
    private static final String TK = "FROM support_tickets t LEFT JOIN users u ON u.id = t.user_id LEFT JOIN businesses b ON b.id = t.business_id WHERE TRUE";
    private static final String OPEN_ST = "t.status IN ('NEW', 'OPEN', 'WAITING_ON_USER')";
    private static final String FIRST_REPLY = "(SELECT MIN(m.created_at) FROM support_messages m WHERE m.ticket_id = t.id AND m.author_type = 'ADMIN' AND NOT m.internal AND m.created_at >= t.created_at)";

    private final AnalyticsBKit kit;

    public AnalyticsBSupportService(AnalyticsBKit kit) {
        this.kit = kit;
    }

    record Tk(Timestamp createdAt, Timestamp firstReply, Timestamp resolvedAt) {}

    private List<Tk> tickets(AnalyticsBCtx c) {
        List<Tk> out = new ArrayList<>();
        for (Map<String, Object> r : kit.rows("SELECT t.created_at, " + FIRST_REPLY + " AS first_reply, t.resolved_at " + TK + " AND t.created_at >= ? AND t.created_at < ?" + REAL_T
                + " ORDER BY t.created_at DESC LIMIT 5000", c.w().start(), c.w().end(), c.test())) {
            out.add(new Tk((Timestamp) r.get("created_at"), (Timestamp) r.get("first_reply"), (Timestamp) r.get("resolved_at")));
        }
        return out;
    }

    static List<Double> firstReplyMinutes(List<Tk> rows) {
        List<Double> out = new ArrayList<>();
        for (Tk t : rows) if (t.firstReply() != null) out.add(Math.max(0, (t.firstReply().getTime() - t.createdAt().getTime()) / 60_000.0));
        return out;
    }

    static List<Double> resolutionHours(List<Tk> rows) {
        List<Double> out = new ArrayList<>();
        for (Tk t : rows) if (t.resolvedAt() != null) out.add(Math.max(0, (t.resolvedAt().getTime() - t.createdAt().getTime()) / 3_600_000.0));
        return out;
    }

    /** SLA of first replies at "now": compliant = replied within 24 h; breach = replied later, or unreplied after 24 h. */
    static long[] slaCounts(List<Tk> rows, long nowMs) {
        long compliant = 0;
        long breaches = 0;
        long openBreaches = 0;
        for (Tk t : rows) {
            double ageH = (nowMs - t.createdAt().getTime()) / 3_600_000.0;
            if (t.firstReply() != null) {
                if ((t.firstReply().getTime() - t.createdAt().getTime()) / 3_600_000.0 <= 24) compliant++;
                else breaches++;
            } else if (ageH > 24) {
                breaches++;
                openBreaches++;
            }
        }
        return new long[] {compliant, breaches, openBreaches};
    }

    // ----- summary, tickets -----

    public Map<String, Object> summary(AnalyticsBCtx c) {
        List<Tk> rows = tickets(c);
        long[] sla = slaCounts(rows, System.currentTimeMillis());
        Long open = kit.jdbc().queryForObject("SELECT COUNT(*) " + TK + " AND " + OPEN_ST + REAL_T, Long.class, c.test());
        Long waiting = kit.jdbc().queryForObject("SELECT COUNT(*) " + TK + " AND (t.status = 'NEW' OR (t.status IN ('OPEN', 'RESOLVED') AND t.last_author_type = 'USER'))" + REAL_T, Long.class, c.test());
        Long pending = kit.jdbc().queryForObject("SELECT COUNT(*) FROM android_tester_requests WHERE status = 'PENDING'", Long.class);
        Double per100 = per100(c, rows.size());
        return map("open", open == null ? 0 : open, "waitingOnUs", waiting == null ? 0 : waiting, "firstReplyMedianMin", AnalyticsBStats.median(firstReplyMinutes(rows)),
                "firstReplyN", firstReplyMinutes(rows).size(), "resolutionMedianHours", AnalyticsBStats.median(resolutionHours(rows)), "slaBreaches", sla[1],
                "testersPending", pending == null ? 0 : pending, "ticketsPer100Bookings", per100, "ticketsInRange", rows.size());
    }

    private long bookings(AnalyticsBCtx c) {
        Long v = kit.jdbc().queryForObject("SELECT COUNT(*) FROM appointments a JOIN businesses b ON b.id = a.business_id WHERE a.created_at >= ? AND a.created_at < ? AND a.status <> 'CANCELLED'" + realBiz("b"),
                Long.class, c.w().start(), c.w().end(), c.test());
        return v == null ? 0 : v;
    }

    private Double per100(AnalyticsBCtx c, long tickets) {
        long b = bookings(c);
        return b <= 0 ? null : Math.round(tickets * 1000.0 / b) / 10.0;
    }

    public Map<String, Object> ticketsPanel(AnalyticsBCtx c) {
        String from = TK + " AND t.created_at >= ? AND t.created_at < ?" + REAL_T;
        Object[] a = {c.w().start(), c.w().end(), c.test()};
        return map("created", kit.series(c, "SELECT " + bucket(day("t.created_at"), c.grain()) + " AS t, COUNT(*) AS v " + from + " GROUP BY 1", a, "v"),
                "byCategory", kit.keyCounts("SELECT COALESCE(t.category, '?') AS k, COUNT(*) AS c " + from + " GROUP BY 1 ORDER BY 2 DESC", a),
                "byRequester", kit.keyCounts("SELECT COALESCE(t.requester_type, '?') AS k, COUNT(*) AS c " + from + " GROUP BY 1 ORDER BY 2 DESC", a),
                "byStatus", kit.keyCounts("SELECT t.status AS k, COUNT(*) AS c " + from + " GROUP BY 1 ORDER BY 2 DESC", a),
                "byPriority", kit.keyCounts("SELECT COALESCE(t.priority, '?') AS k, COUNT(*) AS c " + from + " GROUP BY 1 ORDER BY 2 DESC", a));
    }

    // ----- response times, SLA -----

    public Map<String, Object> responseTimes(AnalyticsBCtx c) {
        List<Tk> rows = tickets(c);
        List<Double> fr = firstReplyMinutes(rows);
        List<Double> rs = resolutionHours(rows);
        Map<LocalDate, List<Tk>> byBucket = new TreeMap<>();
        for (LocalDate t : c.w().buckets(c.grain())) byBucket.put(t, new ArrayList<>());
        for (Tk t : rows) {
            List<Tk> l = byBucket.get(AnalyticsBWindow.bucketOf(t.createdAt(), c.grain()));
            if (l != null) l.add(t);
        }
        List<Map<String, Object>> series = new ArrayList<>();
        for (var e : byBucket.entrySet()) {
            List<Double> f = firstReplyMinutes(e.getValue());
            series.add(map("t", e.getKey().toString(), "v", AnalyticsBStats.median(f), "firstReplyMedianMin", AnalyticsBStats.median(f),
                    "resolutionMedianHours", AnalyticsBStats.median(resolutionHours(e.getValue())), "n", f.size()));
        }
        if (fr.size() < 5) c.note("Fewer than 5 replied tickets: medians are shaky, read the histogram counts.");
        return map("firstReply", map("medianMin", AnalyticsBStats.median(fr), "p90Min", AnalyticsBStats.percentile(fr, 90), "n", fr.size(),
                        "histogram", AnalyticsBStats.histogram(fr, FIRST_EDGES, FIRST_LABELS)),
                "resolution", map("medianHours", AnalyticsBStats.median(rs), "p90Hours", AnalyticsBStats.percentile(rs, 90), "n", rs.size(),
                        "histogram", AnalyticsBStats.histogram(rs, RESOLVE_EDGES, RESOLVE_LABELS)),
                "series", series);
    }

    public Map<String, Object> sla(AnalyticsBCtx c) {
        long now = System.currentTimeMillis();
        List<Tk> rows = tickets(c);
        long[] all = slaCounts(rows, now);
        Map<LocalDate, List<Tk>> byBucket = new TreeMap<>();
        for (LocalDate t : c.w().buckets(c.grain())) byBucket.put(t, new ArrayList<>());
        for (Tk t : rows) {
            List<Tk> l = byBucket.get(AnalyticsBWindow.bucketOf(t.createdAt(), c.grain()));
            if (l != null) l.add(t);
        }
        List<Map<String, Object>> series = new ArrayList<>();
        for (var e : byBucket.entrySet()) {
            long[] s = slaCounts(e.getValue(), now);
            Map<String, Object> m = new java.util.LinkedHashMap<>(AnalyticsBStats.rate(s[0], s[0] + s[1]));
            m.put("t", e.getKey().toString());
            series.add(m);
        }
        return map("limitHours", 24, "breachedInRange", all[1], "breachedOpen", all[2], "compliance", AnalyticsBStats.rate(all[0], all[0] + all[1]), "series", series);
    }

    // ----- backlog, per bookings -----

    public Map<String, Object> backlog(AnalyticsBCtx c) {
        List<Double> ages = new ArrayList<>();
        for (Map<String, Object> r : kit.rows("SELECT EXTRACT(EPOCH FROM (now() - COALESCE(t.last_message_at, t.created_at))) / 3600.0 AS h " + TK
                + " AND (t.status = 'NEW' OR (t.status IN ('OPEN', 'RESOLVED') AND t.last_author_type = 'USER'))" + REAL_T + " LIMIT 5000", c.test())) {
            ages.add(Math.max(0, d(r.get("h"))));
        }
        Long open = kit.jdbc().queryForObject("SELECT COUNT(*) " + TK + " AND " + OPEN_ST + REAL_T, Long.class, c.test());
        double max = ages.stream().mapToDouble(Double::doubleValue).max().orElse(0);
        return map("open", open == null ? 0 : open, "waitingOnUs", ages.size(), "histogram", AnalyticsBStats.histogram(ages, BACKLOG_EDGES, BACKLOG_LABELS),
                "oldestDays", ages.isEmpty() ? null : AnalyticsBStats.round1(max / 24.0),
                "byAssignee", kit.keyCounts("SELECT COALESCE(NULLIF(t.assignee, ''), 'unassigned') AS k, COUNT(*) AS c " + TK + " AND " + OPEN_ST + REAL_T + " GROUP BY 1 ORDER BY 2 DESC LIMIT 20", c.test()));
    }

    public Map<String, Object> perBookings(AnalyticsBCtx c) {
        List<Map<String, Object>> tk = kit.series(c, "SELECT " + bucket(day("t.created_at"), c.grain()) + " AS t, COUNT(*) AS v " + TK + " AND t.created_at >= ? AND t.created_at < ?" + REAL_T + " GROUP BY 1",
                new Object[] {c.w().start(), c.w().end(), c.test()}, "v");
        List<Map<String, Object>> bk = kit.series(c, "SELECT " + bucket(day("a.created_at"), c.grain()) + " AS t, COUNT(*) AS v FROM appointments a JOIN businesses b ON b.id = a.business_id "
                + "WHERE a.created_at >= ? AND a.created_at < ? AND a.status <> 'CANCELLED'" + realBiz("b") + " GROUP BY 1", new Object[] {c.w().start(), c.w().end(), c.test()}, "v");
        List<Map<String, Object>> series = new ArrayList<>();
        long tt = 0;
        long bb = 0;
        for (int i = 0; i < tk.size(); i++) {
            long t = n(tk.get(i).get("v"));
            long b = n(bk.get(i).get("v"));
            tt += t;
            bb += b;
            series.add(map("t", tk.get(i).get("t"), "tickets", t, "bookings", b, "per100", b <= 0 ? null : Math.round(t * 1000.0 / b) / 10.0, "v", b <= 0 ? null : Math.round(t * 1000.0 / b) / 10.0));
        }
        return map("series", series, "current", bb <= 0 ? null : Math.round(tt * 1000.0 / bb) / 10.0, "n", bb);
    }

    // ----- inbox, queues -----

    private Map<String, Object> inboxType(String type, String sqlHours) {
        List<Double> ages = new ArrayList<>();
        for (Map<String, Object> r : kit.rows(sqlHours + " LIMIT 5000")) ages.add(Math.max(0, d(r.get("h"))));
        double max = ages.stream().mapToDouble(Double::doubleValue).max().orElse(0);
        return map("type", type, "open", ages.size(), "oldestHours", ages.isEmpty() ? null : AnalyticsBStats.round1(max), "aging", AnalyticsBStats.histogram(ages, INBOX_EDGES, INBOX_LABELS));
    }

    public Map<String, Object> inbox(AnalyticsBCtx c) {
        String h = "EXTRACT(EPOCH FROM (now() - ";
        List<Map<String, Object>> by = new ArrayList<>();
        by.add(inboxType("support", "SELECT " + h + "COALESCE(t.last_message_at, t.created_at))) / 3600.0 AS h FROM support_tickets t WHERE (t.status = 'NEW' OR (t.status IN ('OPEN', 'RESOLVED') AND t.last_author_type = 'USER'))"));
        by.add(inboxType("review_report", "SELECT " + h + "created_at)) / 3600.0 AS h FROM review_reports WHERE status <> 'CLOSED'"));
        by.add(inboxType("content_report", "SELECT " + h + "created_at)) / 3600.0 AS h FROM content_reports WHERE status = 'OPEN'"));
        by.add(inboxType("abuse_case", "SELECT " + h + "opened_at)) / 3600.0 AS h FROM abuse_cases WHERE status IN ('OPEN', 'INVESTIGATING')"));
        by.add(inboxType("salon_lead", "SELECT " + h + "created_at)) / 3600.0 AS h FROM salon_leads WHERE status = 'NEW'"));
        by.add(inboxType("android_tester", "SELECT " + h + "created_at)) / 3600.0 AS h FROM android_tester_requests WHERE status = 'PENDING'"));
        by.add(inboxType("assisted_onboarding", "SELECT " + h + "created_at)) / 3600.0 AS h FROM assisted_salons WHERE claimed_at IS NULL AND revoked_at IS NULL"));
        long total = 0;
        for (Map<String, Object> m : by) total += n(m.get("open"));
        c.note("Counts are right now (a queue has no history); the range does not change them.");
        return map("byType", by, "total", total);
    }

    public Map<String, Object> onboardingQueue(AnalyticsBCtx c) {
        Map<String, Object> r = kit.jdbc().queryForMap("SELECT COUNT(*) FILTER (WHERE a.claimed_at IS NULL AND a.revoked_at IS NULL) AS unclaimed, "
                + "COUNT(*) FILTER (WHERE a.claimed_at IS NULL AND a.revoked_at IS NULL AND a.invite_sent_at IS NULL) AS not_sent, "
                + "COUNT(*) FILTER (WHERE a.claimed_at IS NULL AND a.revoked_at IS NULL AND a.token_expires_at < now()) AS expired, "
                + "COUNT(*) FILTER (WHERE a.claimed_at IS NOT NULL) AS claimed FROM assisted_salons a LEFT JOIN businesses b ON b.id = a.business_id WHERE TRUE" + realBiz("b"), c.test());
        List<Map<String, Object>> list = new ArrayList<>();
        for (Map<String, Object> x : kit.rows("SELECT b.public_id, a.invite_count, a.invite_sent_at, a.token_expires_at < now() AS expired, "
                + "EXTRACT(EPOCH FROM (now() - a.created_at)) / 86400.0 AS age FROM assisted_salons a LEFT JOIN businesses b ON b.id = a.business_id "
                + "WHERE a.claimed_at IS NULL AND a.revoked_at IS NULL" + realBiz("b") + " ORDER BY a.created_at LIMIT 50", c.test())) {
            String state = x.get("invite_sent_at") == null ? "notSent" : Boolean.TRUE.equals(x.get("expired")) ? "expired" : "sent";
            list.add(map("salonId", x.get("public_id") == null ? null : String.valueOf(x.get("public_id")), "inviteCount", n(x.get("invite_count")),
                    "invitedAt", x.get("invite_sent_at") == null ? null : x.get("invite_sent_at").toString(), "ageDays", AnalyticsBStats.round1(d(x.get("age"))), "state", state));
        }
        long un = n(r.get("unclaimed"));
        long cl = n(r.get("claimed"));
        return map("unclaimed", un, "inviteNotSent", n(r.get("not_sent")), "expired", n(r.get("expired")), "claimed", cl, "claimRate", AnalyticsBStats.rate(cl, cl + un), "list", list);
    }

    public Map<String, Object> testers(AnalyticsBCtx c) {
        Map<String, Object> r = kit.jdbc().queryForMap("SELECT COUNT(*) FILTER (WHERE status = 'PENDING') AS pending, "
                + "COALESCE(MAX(EXTRACT(EPOCH FROM (now() - created_at)) / 86400.0) FILTER (WHERE status = 'PENDING'), 0) AS oldest FROM android_tester_requests");
        long pending = n(r.get("pending"));
        return map("byStatus", kit.keyCounts("SELECT status AS k, COUNT(*) AS c FROM android_tester_requests GROUP BY 1 ORDER BY 2 DESC"),
                "byApp", kit.keyCounts("SELECT COALESCE(app, '?') AS k, COUNT(*) AS c FROM android_tester_requests GROUP BY 1 ORDER BY 2 DESC"),
                "pending", pending, "oldestPendingDays", pending == 0 ? null : AnalyticsBStats.round1(d(r.get("oldest"))),
                "series", kit.series(c, "SELECT " + bucket(day("created_at"), c.grain()) + " AS t, COUNT(*) AS v FROM android_tester_requests WHERE created_at >= ? AND created_at < ? GROUP BY 1",
                        new Object[] {c.w().start(), c.w().end()}, "v"));
    }

    public Map<String, Object> leads(AnalyticsBCtx c) {
        Long stale = kit.jdbc().queryForObject("SELECT COUNT(*) FROM salon_leads WHERE status = 'NEW' AND created_at < now() - interval '24 hours'", Long.class);
        Object[] w = {c.w().start(), c.w().end()};
        c.note("First-touch time of a lead is not recorded (only the current status), so only the unhandled count is shown.");
        return map("byStatus", kit.keyCounts("SELECT status AS k, COUNT(*) AS c FROM salon_leads WHERE created_at >= ? AND created_at < ? GROUP BY 1 ORDER BY 2 DESC", w),
                "bySource", kit.keyCounts("SELECT COALESCE(source, '?') AS k, COUNT(*) AS c FROM salon_leads WHERE created_at >= ? AND created_at < ? GROUP BY 1 ORDER BY 2 DESC", w),
                "series", kit.series(c, "SELECT " + bucket(day("created_at"), c.grain()) + " AS t, COUNT(*) AS v FROM salon_leads WHERE created_at >= ? AND created_at < ? GROUP BY 1", w, "v"),
                "newUnhandled24h", stale == null ? 0 : stale);
    }

    public Map<String, Object> queues(AnalyticsBCtx c) {
        Object[] w = {c.w().start(), c.w().end()};
        Map<String, Object> ob = kit.jdbc().queryForMap("SELECT COUNT(*) FILTER (WHERE status = 'SENT') AS sent, COUNT(*) FILTER (WHERE status = 'FAILED') AS failed, "
                + "COUNT(*) FILTER (WHERE status = 'BLOCKED') AS blocked FROM message_outbox WHERE created_at >= ? AND created_at < ?", w);
        Long pay = kit.jdbc().queryForObject("SELECT COUNT(*) FROM payment_attempts WHERE resolved_at IS NULL", Long.class);
        c.note("message_outbox is a send log (SENT, FAILED, BLOCKED), not a waiting queue; ops_alerts status is the alert's own delivery (SENT, FAILED, SKIPPED).");
        return map("outbox", map("sent", n(ob.get("sent")), "failed", n(ob.get("failed")), "blocked", n(ob.get("blocked"))),
                "opsAlerts", map("total", kit.keyCounts("SELECT status AS k, COUNT(*) AS c FROM ops_alerts WHERE created_at >= ? AND created_at < ? GROUP BY 1 ORDER BY 2 DESC", w),
                        "bySeverity", kit.keyCounts("SELECT severity AS k, COUNT(*) AS c FROM ops_alerts WHERE created_at >= ? AND created_at < ? GROUP BY 1 ORDER BY 2 DESC", w),
                        "byKind", kit.keyCounts("SELECT kind AS k, COUNT(*) AS c FROM ops_alerts WHERE created_at >= ? AND created_at < ? GROUP BY 1 ORDER BY 2 DESC LIMIT 20", w)),
                "paymentsPending", pay == null ? 0 : pay);
    }
}
