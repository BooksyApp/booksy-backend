package com.booksy.platform.analytics.v2;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import com.booksy.platform.inbox.InboxService;

/**
 * {@code metric_daily}: the nightly snapshot of state metrics that have no history (V459). Keys: salons.live, salons.bookable,
 * salons.approved, salons.pending, salons.suspended, salons.active7d, salons.active30d, customers.total, customers.active7d,
 * customers.active30d, mrr.azn, wallet.liability.azn, pipeline.stage.&lt;STAGE&gt;, inbox.open.total, inbox.open.&lt;TYPE&gt;, tickets.open.
 * No backfill: a series starts the day the job first ran. A metric that cannot be computed that day is stored as NULL (never 0).
 */
@Service
public class MetricDailyService {

    private static final Logger log = LoggerFactory.getLogger(MetricDailyService.class);

    static final Map<String, String> LABELS = new LinkedHashMap<>();
    static {
        LABELS.put("salons.live", "Canlı salonlar");
        LABELS.put("salons.bookable", "Rezerv edilə bilən salonlar");
        LABELS.put("salons.approved", "Təsdiqli salonlar");
        LABELS.put("salons.pending", "Təsdiq gözləyən salonlar");
        LABELS.put("salons.suspended", "Dayandırılmış salonlar");
        LABELS.put("salons.active7d", "Aktiv salonlar (7 gün)");
        LABELS.put("salons.active30d", "Aktiv salonlar (30 gün)");
        LABELS.put("customers.total", "Müştərilər (cəmi)");
        LABELS.put("customers.active7d", "Aktiv müştərilər (7 gün)");
        LABELS.put("customers.active30d", "Aktiv müştərilər (30 gün)");
        LABELS.put("mrr.azn", "MRR (AZN)");
        LABELS.put("wallet.liability.azn", "Cüzdan öhdəliyi (AZN)");
        LABELS.put("inbox.open.total", "Açıq gələnlər qutusu");
        LABELS.put("tickets.open", "Açıq biletlər");
    }

    private final JdbcTemplate jdbc;
    private final SalonsService salons;
    private final org.springframework.beans.factory.ObjectProvider<InboxService> inbox;

    /** Inbox is optional: a failing source must never break the snapshot. */
    public MetricDailyService(JdbcTemplate jdbc, SalonsService salons, org.springframework.beans.factory.ObjectProvider<InboxService> inbox) {
        this.jdbc = jdbc;
        this.salons = salons;
        this.inbox = inbox;
    }

    static String label(String metric) {
        String l = LABELS.get(metric);
        if (l != null) return l;
        if (metric.startsWith("pipeline.stage.")) return "Pipeline: " + metric.substring("pipeline.stage.".length());
        if (metric.startsWith("inbox.open.")) return "Gələnlər qutusu: " + metric.substring("inbox.open.".length());
        return metric;
    }

    /** Open inbox counts by type (FULL level); empty when the inbox cannot be read. */
    Map<String, Long> openInboxByType() {
        try {
            InboxService svc = inbox.getIfAvailable();
            if (svc == null) return Map.of();
            return svc.list("FULL", "", "OPEN", null, 1, null).counts().byType();
        } catch (RuntimeException e) {
            log.warn("metric_daily: inbox counts unavailable: {}", e.toString());
            return Map.of();
        }
    }

    long openTickets() {
        Long n = jdbc.queryForObject("SELECT COUNT(*) FROM support_tickets WHERE status NOT IN ('RESOLVED', 'CLOSED')", Long.class);
        return n == null ? 0 : n;
    }

    /** MRR in AZN: plan price (or the salon's override) of ACTIVE/PAST_DUE subscriptions of real salons; null when it cannot be computed. */
    BigDecimal mrrAzn() {
        try {
            return jdbc.queryForObject("SELECT COALESCE(SUM(COALESCE(o.amount, p.monthly_price)), 0) FROM business_subscriptions s JOIN businesses b ON b.id = s.business_id AND NOT COALESCE(b.is_test, FALSE) "
                    + "JOIN billing_plans p ON p.id = s.plan_id LEFT JOIN salon_price_overrides o ON o.business_id = s.business_id AND o.kind = 'PLAN' AND o.ref_id = p.id "
                    + "WHERE s.status IN ('ACTIVE', 'PAST_DUE') AND COALESCE(o.currency, p.currency) = 'AZN' AND COALESCE(o.amount, p.monthly_price) > 0", BigDecimal.class);
        } catch (RuntimeException e) {
            log.warn("metric_daily: MRR not computable: {}", e.toString());
            return null;
        }
    }

    BigDecimal walletLiability() {
        try {
            return jdbc.queryForObject("SELECT COALESCE(SUM(balance), 0) FROM booqi_wallets WHERE currency = 'AZN'", BigDecimal.class);
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** Computes today's values. Each metric is guarded: one failure leaves that key NULL and keeps the rest. */
    Map<String, BigDecimal> collect() {
        Map<String, BigDecimal> m = new LinkedHashMap<>();
        guard(m, "salons.live", () -> BigDecimal.valueOf(salons.liveCount(false)));
        guard(m, "salons.bookable", () -> BigDecimal.valueOf(salons.bookableCount(false)));
        guard(m, "salons.approved", () -> BigDecimal.valueOf(jdbc.queryForObject("SELECT COUNT(*) FROM businesses b WHERE " + AnalyticsDefinitions.approvedSalon(false), Long.class)));
        guard(m, "salons.pending", () -> BigDecimal.valueOf(jdbc.queryForObject("SELECT COUNT(*) FROM businesses b WHERE b.approval_status = 'PENDING' AND NOT COALESCE(b.is_test, FALSE)", Long.class)));
        guard(m, "salons.suspended", () -> BigDecimal.valueOf(jdbc.queryForObject("SELECT COUNT(*) FROM businesses b WHERE b.suspended_at IS NOT NULL AND NOT COALESCE(b.is_test, FALSE)", Long.class)));
        for (int d : new int[] {7, 30}) {
            guard(m, "salons.active" + d + "d", () -> BigDecimal.valueOf(jdbc.queryForObject("SELECT COUNT(DISTINCT a.business_id) FROM appointments a JOIN businesses b ON b.id = a.business_id WHERE "
                    + AnalyticsDefinitions.liveSalon(false) + " AND a.booking_source IN " + AnalyticsDefinitions.ONLINE_SOURCES + " AND a.status <> 'CANCELLED' AND a.created_at >= NOW() - make_interval(days => ?)", Long.class, d)));
            guard(m, "customers.active" + d + "d", () -> BigDecimal.valueOf(jdbc.queryForObject("SELECT COUNT(DISTINCT e) FROM (SELECT lower(a.client_email) AS e FROM appointments a JOIN businesses b ON b.id = a.business_id WHERE "
                    + AnalyticsDefinitions.realBooking(false) + " AND a.booking_source IN " + AnalyticsDefinitions.ONLINE_SOURCES + " AND COALESCE(a.client_email, '') <> '' AND (a.created_at >= NOW() - make_interval(days => ?) "
                    + "OR (a.cancelled_by = 'CUSTOMER' AND a.cancelled_at >= NOW() - make_interval(days => ?))) "
                    + "UNION SELECT lower(u.email) FROM reviews r JOIN users u ON u.id = r.user_id WHERE " + AnalyticsDefinitions.customerUser(false) + " AND r.created_at >= NOW() - make_interval(days => ?)) x", Long.class, d, d, d)));
        }
        guard(m, "customers.total", () -> BigDecimal.valueOf(jdbc.queryForObject("SELECT COUNT(*) FROM users u WHERE " + AnalyticsDefinitions.customerUser(false), Long.class)));
        m.put("mrr.azn", mrrAzn());
        m.put("wallet.liability.azn", walletLiability());
        guard(m, "tickets.open", () -> BigDecimal.valueOf(openTickets()));
        try {
            jdbc.query("SELECT stage, COUNT(*) AS c FROM pipeline_leads GROUP BY stage", rs -> {
                m.put("pipeline.stage." + rs.getString("stage"), BigDecimal.valueOf(rs.getLong("c")));
            });
        } catch (RuntimeException e) {
            log.warn("metric_daily: pipeline stages unavailable: {}", e.toString());
        }
        Map<String, Long> byType = openInboxByType();
        if (!byType.isEmpty()) {
            long total = 0;
            for (Map.Entry<String, Long> e : byType.entrySet()) {
                m.put("inbox.open." + e.getKey(), BigDecimal.valueOf(e.getValue()));
                total += e.getValue();
            }
            m.put("inbox.open.total", BigDecimal.valueOf(total));
        }
        return m;
    }

    private static void guard(Map<String, BigDecimal> m, String key, java.util.function.Supplier<BigDecimal> f) {
        try {
            m.put(key, f.get());
        } catch (RuntimeException e) {
            log.warn("metric_daily: {} not computed: {}", key, e.toString());
            m.put(key, null);
        }
    }

    /** Writes (or overwrites) the snapshot of the Baku day. Returns the number of rows. */
    public int snapshot(LocalDate day) {
        Map<String, BigDecimal> values = collect();
        for (Map.Entry<String, BigDecimal> e : values.entrySet()) {
            jdbc.update("INSERT INTO metric_daily (day, metric, value, recorded_at) VALUES (?, ?, ?, NOW()) ON CONFLICT (day, metric) DO UPDATE SET value = EXCLUDED.value, recorded_at = NOW()",
                    java.sql.Date.valueOf(day), e.getKey(), e.getValue());
        }
        return values.size();
    }

    public boolean hasSnapshot(LocalDate day) {
        Long n = jdbc.queryForObject("SELECT COUNT(*) FROM metric_daily WHERE day = ?", Long.class, java.sql.Date.valueOf(day));
        return n != null && n > 0;
    }

    /** Series of one metric between two Baku days: [{t, v}] (days without a snapshot are absent). */
    public List<Map<String, Object>> series(String metric, LocalDate from, LocalDate to) {
        return jdbc.query("SELECT day, value FROM metric_daily WHERE metric = ? AND day BETWEEN ? AND ? ORDER BY day", (rs, i) -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("t", rs.getDate("day").toLocalDate().toString());
            BigDecimal v = rs.getBigDecimal("value");
            m.put("v", v == null ? null : v.stripTrailingZeros().scale() < 0 ? v.setScale(0) : v);
            return m;
        }, metric, java.sql.Date.valueOf(from), java.sql.Date.valueOf(to));
    }

    /** Every metric with its first snapshot day (null when it has none yet). Known keys come first. */
    public List<Map<String, Object>> available() {
        Map<String, String> since = new LinkedHashMap<>();
        jdbc.query("SELECT metric, MIN(day) AS since FROM metric_daily GROUP BY metric ORDER BY metric", rs -> {
            since.put(rs.getString("metric"), rs.getDate("since").toLocalDate().toString());
        });
        List<String> keys = new ArrayList<>(LABELS.keySet());
        for (String k : since.keySet()) if (!keys.contains(k)) keys.add(k);
        List<Map<String, Object>> out = new ArrayList<>();
        for (String k : keys) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("metric", k);
            m.put("label", label(k));
            m.put("since", since.get(k));
            out.add(m);
        }
        return out;
    }

    public String firstSnapshot(String metric) {
        List<String> r = jdbc.query("SELECT MIN(day) FROM metric_daily WHERE metric = ?", (rs, i) -> rs.getDate(1) == null ? null : rs.getDate(1).toLocalDate().toString(), metric);
        return r.isEmpty() ? null : r.get(0);
    }
}
