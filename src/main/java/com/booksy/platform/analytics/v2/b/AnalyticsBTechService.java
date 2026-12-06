package com.booksy.platform.analytics.v2.b;

import static com.booksy.platform.analytics.v2.b.AnalyticsBKit.bucket;
import static com.booksy.platform.analytics.v2.b.AnalyticsBKit.day;
import static com.booksy.platform.analytics.v2.b.AnalyticsBKit.map;
import static com.booksy.platform.analytics.v2.b.AnalyticsBKit.n;
import static com.booksy.platform.analytics.v2.b.AnalyticsBKit.realBiz;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.info.BuildProperties;
import org.springframework.stereotype.Service;

import com.booksy.platform.ops.ReleasesService;

/** Tech panels (domain 10): delivery failures, 5xx from the audit log, data volume, releases and job locks. */
@Service
public class AnalyticsBTechService {

    /** Tables whose weekly row growth is shown: fixed list (never caller input) with their timestamp column. */
    static final String[][] GROWTH = {
        {"funnel_events", "created_at"}, {"notification_log", "created_at"}, {"audit_log", "created_at"}, {"message_outbox", "created_at"},
        {"appointments", "created_at"}, {"search_log", "at"}, {"login_attempts", "created_at"}, {"reminder_deliveries", "created_at"}};

    private final AnalyticsBKit kit;
    private final ReleasesService releases;
    private final ObjectProvider<BuildProperties> build;

    public AnalyticsBTechService(AnalyticsBKit kit, ReleasesService releases, ObjectProvider<BuildProperties> build) {
        this.kit = kit;
        this.releases = releases;
        this.build = build;
    }

    private List<Map<String, Object>> byChannel(AnalyticsBCtx c) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> x : kit.rows("SELECT nl.channel, COUNT(*) FILTER (WHERE nl.status = 'SENT') AS sent, COUNT(*) FILTER (WHERE nl.status = 'FAILED') AS failed "
                + "FROM notification_log nl LEFT JOIN appointments ap ON ap.id = nl.booking_id LEFT JOIN businesses b ON b.id = ap.business_id "
                + "WHERE nl.created_at >= ? AND nl.created_at < ?" + realBiz("b") + " GROUP BY 1 ORDER BY 2 DESC", c.w().start(), c.w().end(), c.test())) {
            long s = n(x.get("sent"));
            long f = n(x.get("failed"));
            out.add(map("channel", x.get("channel"), "sent", s, "failed", f, "rate", AnalyticsBStats.rate(s, s + f)));
        }
        return out;
    }

    public Map<String, Object> delivery(AnalyticsBCtx c) {
        var w = c.w();
        List<Map<String, Object>> series = kit.series(c, "SELECT " + bucket(day("nl.created_at"), c.grain()) + " AS t, COUNT(*) FILTER (WHERE nl.status = 'SENT') AS sent, COUNT(*) FILTER (WHERE nl.status = 'FAILED') AS failed "
                + "FROM notification_log nl LEFT JOIN appointments ap ON ap.id = nl.booking_id LEFT JOIN businesses b ON b.id = ap.business_id WHERE nl.created_at >= ? AND nl.created_at < ?" + realBiz("b") + " GROUP BY 1",
                new Object[] {w.start(), w.end(), c.test()}, "sent", "failed");
        for (Map<String, Object> row : series) row.put("v", row.get("failed"));
        List<Map<String, Object>> outbox = new ArrayList<>();
        for (Map<String, Object> x : kit.rows("SELECT channel, status, COUNT(*) AS cnt FROM message_outbox WHERE created_at >= ? AND created_at < ? GROUP BY 1, 2 ORDER BY 1, 2", w.start(), w.end())) {
            outbox.add(map("channel", x.get("channel"), "status", x.get("status"), "count", n(x.get("cnt"))));
        }
        c.note("Open, click and bounce events need provider webhooks and are not available. Channels: notification_log (EMAIL, PUSH, ...) and message_outbox (SMS, WHATSAPP).");
        return map("byChannel", byChannel(c), "series", series, "outbox", outbox);
    }

    private Map<String, Object> serverErrorTotals(AnalyticsBCtx c) {
        return kit.jdbc().queryForMap("SELECT COUNT(*) AS total, COUNT(*) FILTER (WHERE a.status >= 500) AS errs FROM audit_log a LEFT JOIN businesses b ON b.id = a.business_id "
                + "WHERE a.created_at >= ? AND a.created_at < ?" + realBiz("b"), c.w().start(), c.w().end(), c.test());
    }

    public Map<String, Object> serverErrors(AnalyticsBCtx c) {
        var w = c.w();
        Map<String, Object> t = serverErrorTotals(c);
        List<Map<String, Object>> series = kit.series(c, "SELECT " + bucket(day("a.created_at"), c.grain()) + " AS t, COUNT(*) FILTER (WHERE a.status >= 500) AS num, COUNT(*) AS n "
                + "FROM audit_log a LEFT JOIN businesses b ON b.id = a.business_id WHERE a.created_at >= ? AND a.created_at < ?" + realBiz("b") + " GROUP BY 1",
                new Object[] {w.start(), w.end(), c.test()}, "num", "n");
        for (Map<String, Object> row : series) row.put("v", AnalyticsBStats.pct(n(row.get("num")), n(row.get("n"))));
        List<Map<String, Object>> byPath = new ArrayList<>();
        for (Map<String, Object> x : kit.rows("SELECT regexp_replace(COALESCE(a.path, '?'), '[0-9a-fA-F-]{6,}', ':id', 'g') AS p, COUNT(*) AS cnt FROM audit_log a LEFT JOIN businesses b ON b.id = a.business_id "
                + "WHERE a.status >= 500 AND a.created_at >= ? AND a.created_at < ?" + realBiz("b") + " GROUP BY 1 ORDER BY 2 DESC LIMIT 20", w.start(), w.end(), c.test())) {
            byPath.add(map("path", x.get("p"), "count", n(x.get("cnt"))));
        }
        c.note("audit_log records only audited write requests (POST/PUT/PATCH/DELETE): this is a lower bound of the real 5xx rate; reads and uptime need the BetterStack proxy.");
        return map("total", n(t.get("total")), "errors5xx", n(t.get("errs")), "rate", AnalyticsBStats.rate(n(t.get("errs")), n(t.get("total"))), "series", series, "byPath", byPath);
    }

    public Map<String, Object> dataVolume(AnalyticsBCtx c) {
        List<Map<String, Object>> tables = new ArrayList<>();
        for (Map<String, Object> x : kit.rows("SELECT relname, GREATEST(reltuples, 0)::bigint AS rows, pg_total_relation_size(oid) AS bytes FROM pg_class "
                + "WHERE relkind = 'r' AND relnamespace = 'public'::regnamespace ORDER BY 3 DESC LIMIT 25")) {
            tables.add(map("table", x.get("relname"), "rows", n(x.get("rows")), "bytes", n(x.get("bytes"))));
        }
        Long db = kit.jdbc().queryForObject("SELECT pg_database_size(current_database())", Long.class);
        List<Map<String, Object>> weekly = new ArrayList<>();
        for (String[] g : GROWTH) {
            AnalyticsBCtx wc = new AnalyticsBCtx(c.w(), c.test(), "week", c.notes());
            weekly.add(map("table", g[0], "series", kit.series(wc, "SELECT " + bucket(day(g[1]), "week") + " AS t, COUNT(*) AS v FROM " + g[0] + " WHERE " + g[1] + " >= ? AND " + g[1] + " < ? GROUP BY 1",
                    new Object[] {c.w().start(), c.w().end()}, "v")));
        }
        c.note("Row counts are planner estimates (pg_class.reltuples); weekly rows are exact counts by creation time. Uploads (files) are stored outside the database and are not counted.");
        return map("dbBytes", db == null ? null : db, "tables", tables, "weeklyRows", weekly);
    }

    public Map<String, Object> releases(AnalyticsBCtx c) {
        Map<String, Object> out = new LinkedHashMap<>();
        BuildProperties b = build.getIfAvailable();
        out.put("backend", b == null ? null : map("version", b.getVersion(), "builtAt", b.getTime() == null ? null : b.getTime().toString()));
        out.put("snapshot", releases.snapshot());
        return out;
    }

    public Map<String, Object> jobs(AnalyticsBCtx c) {
        List<Map<String, Object>> locks = new ArrayList<>();
        for (Map<String, Object> x : kit.rows("SELECT name, locked_at, lock_until FROM shedlock ORDER BY name")) {
            locks.add(map("name", x.get("name"), "lockedAt", String.valueOf(x.get("locked_at")), "lockUntil", String.valueOf(x.get("lock_until"))));
        }
        Map<String, Object> pend = kit.jdbc().queryForMap("SELECT COUNT(*) AS cnt, COALESCE(MAX(EXTRACT(EPOCH FROM (now() - created_at)) / 60.0), 0) AS oldest FROM notification_log WHERE status = 'PENDING'");
        Long idem = kit.jdbc().queryForObject("SELECT COUNT(*) FROM idempotency_keys WHERE created_at >= ? AND created_at < ?", Long.class, c.w().start(), c.w().end());
        long pending = n(pend.get("cnt"));
        return map("locks", locks, "pendingNotifications", pending, "oldestPendingMinutes", pending == 0 ? null : AnalyticsBStats.round1(AnalyticsBKit.d(pend.get("oldest"))),
                "idempotencyKeys", idem == null ? 0 : idem);
    }

    public Map<String, Object> summary(AnalyticsBCtx c) {
        long sent = 0;
        long failed = 0;
        for (Map<String, Object> ch : byChannel(c)) {
            sent += n(ch.get("sent"));
            failed += n(ch.get("failed"));
        }
        Map<String, Object> t = serverErrorTotals(c);
        Long outFailed = kit.jdbc().queryForObject("SELECT COUNT(*) FROM message_outbox WHERE status = 'FAILED' AND created_at >= ? AND created_at < ?", Long.class, c.w().start(), c.w().end());
        Long db = kit.jdbc().queryForObject("SELECT pg_database_size(current_database())", Long.class);
        BuildProperties b = build.getIfAvailable();
        return map("deliveryFailureRate", AnalyticsBStats.rate(failed, sent + failed), "serverErrorRate", AnalyticsBStats.rate(n(t.get("errs")), n(t.get("total"))),
                "outboxFailed", outFailed == null ? 0 : outFailed, "dbBytes", db, "backendVersion", b == null ? null : b.getVersion());
    }
}
