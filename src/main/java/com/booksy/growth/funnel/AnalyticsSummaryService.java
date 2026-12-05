package com.booksy.growth.funnel;

import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import com.booksy.growth.seo.SeoSummaryService;
import com.booksy.platform.ops.OpsHints;
import com.booksy.platform.ops.ReleasesService;

/** One call for the Analitika page: devices, funnels, problems and new vs returning. Cached 60 s in memory. */
@Service
public class AnalyticsSummaryService {

    static final long TTL_MS = 60_000;
    static final int MIN_REACHED = 20;
    static final double MIN_LEFT_PCT = 60.0;

    private static final Map<String, String> SALON_LABELS = Map.ofEntries(
            Map.entry("landing_view", "Ana səhifəyə baxış"),
            Map.entry("landing_cta_click", "Düyməyə toxunuş"),
            Map.entry("app_open", "Tətbiq açıldı"),
            Map.entry("welcome_shown", "Salam ekranı"),
            Map.entry("welcome_register_tap", "Qeydiyyata toxundu"),
            Map.entry("register_form_started", "Forma başladı"),
            Map.entry("register_form_submitted", "Forma göndərildi"),
            Map.entry("signup_created", "Hesab yaradıldı"),
            Map.entry("email_code_sent", "E-poçt kodu göndərildi"),
            Map.entry("email_verified", "E-poçt təsdiqləndi"),
            Map.entry("business_created", "Salon yaradıldı"),
            Map.entry("application_approved", "Müraciət təsdiqləndi"),
            Map.entry("first_staff_invited", "İlk işçi dəvət olundu"),
            Map.entry("first_booking_received", "İlk rezerv gəldi"));

    public record Step(String key, String label, long unique) {}

    private record Cached(long at, Map<String, Object> value) {}

    private final JdbcTemplate jdbc;
    private final FunnelReportService salon;
    private final CustomerFunnelReportService customers;
    private final AttributionReportService attribution;
    private final SeoSummaryService seo;
    private final ReleasesService releases;
    private final Map<String, Cached> cache = new ConcurrentHashMap<>();

    public AnalyticsSummaryService(JdbcTemplate jdbc, FunnelReportService salon, CustomerFunnelReportService customers,
            AttributionReportService attribution, SeoSummaryService seo, ReleasesService releases) {
        this.jdbc = jdbc;
        this.salon = salon;
        this.customers = customers;
        this.attribution = attribution;
        this.seo = seo;
        this.releases = releases;
    }

    /**
     * Where the funnel loses people: among steps that at least 20 devices reached, the one where the most
     * left before the next step, provided at least 60% left. Null when there is no such step.
     */
    public static Map<String, Object> stuckAt(List<Step> steps) {
        Step worst = null;
        long worstLost = 0;
        double worstPct = 0;
        for (int i = 0; i + 1 < steps.size(); i++) {
            Step s = steps.get(i);
            if (s.unique() < MIN_REACHED) continue;
            long lost = Math.max(0, s.unique() - steps.get(i + 1).unique());
            double pct = lost * 100.0 / s.unique();
            if (pct >= MIN_LEFT_PCT && lost > worstLost) {
                worst = s;
                worstLost = lost;
                worstPct = pct;
            }
        }
        if (worst == null) return null;
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("key", worst.key());
        m.put("label", worst.label());
        m.put("reached", worst.unique());
        m.put("leftPct", Math.round(worstPct * 10) / 10.0);
        return m;
    }

    public Map<String, Object> summary(LocalDate from, LocalDate to, boolean includeTest) {
        LocalDate today = LocalDate.now(FunnelReportService.ZONE);
        if (to == null) to = today;
        if (from == null) from = to.minusDays(6);
        if (from.isAfter(to)) throw new IllegalArgumentException("from is after to");
        if (from.plusDays(FunnelReportService.MAX_DAYS).isBefore(to)) throw new IllegalArgumentException("range too long");
        String ck = from + "|" + to + "|" + includeTest;
        long now = System.currentTimeMillis();
        Cached c = cache.get(ck);
        if (c != null && now - c.at() < TTL_MS) return c.value();
        Map<String, Object> fresh = build(from, to, includeTest);
        if (cache.size() > 50) cache.clear();
        cache.put(ck, new Cached(now, fresh));
        return fresh;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> build(LocalDate from, LocalDate to, boolean includeTest) {
        Timestamp start = utc(from);
        Timestamp end = utc(to.plusDays(1));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("from", from.toString());
        out.put("to", to.toString());
        out.put("hiddenTestDevices", jdbc.queryForObject("SELECT COUNT(DISTINCT anon_id) FROM funnel_events "
                + "WHERE created_at >= ? AND created_at < ? AND origin IN ('GOOGLE', 'APPLE', 'TEST')", Long.class, start, end));

        // visitors: first touch per anon id, grouped by channel (same logic as the attribution table)
        Map<String, Long> byChannel = new LinkedHashMap<>();
        long real = 0;
        for (Map<String, Object> r : attribution.sources(from, to, includeTest)) {
            long v = ((Number) r.get("visitors")).longValue();
            real += v;
            byChannel.merge(String.valueOf(r.get("source")), v, Long::sum);
        }
        List<Map<String, Object>> top = new ArrayList<>();
        byChannel.entrySet().stream().sorted((a, b) -> Long.compare(b.getValue(), a.getValue())).limit(3).forEach(e -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("channel", e.getKey());
            m.put("visitors", e.getValue());
            top.add(m);
        });
        Map<String, Object> visitors = new LinkedHashMap<>();
        visitors.put("real", real);
        visitors.put("top", top);
        out.put("visitors", visitors);
        long webVisitors = real;

        List<Step> salonSteps = new ArrayList<>();
        for (Map<String, Object> s : (List<Map<String, Object>>) salon.report(from, to, null, null, null, includeTest).get("steps")) {
            if (!Boolean.TRUE.equals(s.get("main"))) continue;
            String key = String.valueOf(s.get("key"));
            salonSteps.add(new Step(key, SALON_LABELS.getOrDefault(key, key), ((Number) s.get("unique")).longValue()));
        }
        out.put("salonFunnel", funnel(salonSteps));

        List<Step> custSteps = new ArrayList<>();
        for (Map<String, Object> s : (List<Map<String, Object>>) customers.report(from, to, null, includeTest).get("steps")) {
            if (!Boolean.TRUE.equals(s.get("main"))) continue;
            custSteps.add(new Step(String.valueOf(s.get("key")), String.valueOf(s.get("label")), ((Number) s.get("unique")).longValue()));
        }
        out.put("customerFunnel", funnel(custSteps));

        Map<String, Object> problems = new LinkedHashMap<>();
        problems.put("failedLogins", jdbc.queryForObject("SELECT COUNT(*) FROM login_attempts la WHERE la.created_at > now() - interval '24 hours' "
                + "AND (la.origin IS NULL OR la.origin NOT IN ('GOOGLE', 'APPLE', 'TEST')) AND " + OpsHints.OPEN_ATTEMPT, Long.class));
        Object issues = seo.summary().get("issues");
        problems.put("seoIssues", issues instanceof List<?> l ? l.size() : 0);
        long down = 0;
        Object links = releases.snapshot().get("links");
        if (links instanceof List<?> l) {
            for (Object o : l) if (o instanceof Map<?, ?> m && "FAIL".equals(m.get("status"))) down++;
        }
        problems.put("linksDown", down);
        problems.put("serverErrors", jdbc.queryForObject("SELECT COUNT(*) FROM audit_log al LEFT JOIN businesses b ON b.id = al.business_id "
                + "WHERE al.status >= 500 AND al.created_at >= ? AND al.created_at < ? AND NOT COALESCE(b.is_test, FALSE)", Long.class, start, end));
        out.put("problems", problems);

        String origin = FunnelDeviceService.originSql(null, includeTest);
        Map<String, Object> nvr = jdbc.query("WITH r AS (SELECT DISTINCT anon_id FROM funnel_events WHERE created_at >= ? AND created_at < ?" + origin + ") "
                + "SELECT COUNT(*) FILTER (WHERE m >= ?) AS n, COUNT(*) FILTER (WHERE m < ?) AS ret FROM ("
                + "SELECT f.anon_id, MIN(f.created_at) AS m FROM funnel_events f JOIN r ON r.anon_id = f.anon_id "
                + "WHERE f.created_at < ? GROUP BY f.anon_id) x", rs -> {
                    rs.next();
                    long n = rs.getLong("n");
                    long ret = rs.getLong("ret");
                    if (n + ret == 0) return null;
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("new", n);
                    m.put("returning", ret);
                    return m;
                }, start, end, start, start, end);
        out.put("newVsReturning", nvr);
        // ONE definition: visitors = distinct anonymous ids of real traffic (all apps) with an event in the range;
        // new = of those, first ever seen inside the range; returning = seen before the range. new + returning == real.
        long all = nvr == null ? 0 : ((Number) nvr.get("new")).longValue() + ((Number) nvr.get("returning")).longValue();
        visitors.put("real", all);
        visitors.put("web", webVisitors);
        String evTail = FunnelDeviceService.originSql(null, includeTest);
        for (String[] pa : new String[][] {{"ios", "ios_customer"}, {"android", "android_customer"}}) {
            visitors.put(pa[0], jdbc.queryForObject("SELECT COUNT(DISTINCT anon_id) FROM funnel_events WHERE app = ? "
                    + "AND created_at >= ? AND created_at < ?" + evTail, Long.class, pa[1], start, end));
        }
        visitors.put("definition", "Ziyarətçi = aralıqda ən azı bir hadisəsi olan real (test olmayan) anonim cihaz; "
                + "yeni = ilk dəfə bu aralıqda görünən, qayıdan = əvvəl də görünən. 'web' yalnız müştəri saytıdır.");

        out.put("byDay", byDay(from, to, start, end, origin));
        AnalyticsRange cur = new AnalyticsRange(from, to);
        AnalyticsRange prev = cur.previous();
        out.put("current", periodCounts(cur, includeTest));
        out.put("previous", periodCounts(prev, includeTest));
        out.put("previousFrom", prev.from().toString());
        out.put("previousTo", prev.to().toString());
        return out;
    }

    /** [{day, new, returning}] per Baku day: devices active that day, split by whether their first event was that day. */
    private List<Map<String, Object>> byDay(LocalDate from, LocalDate to, Timestamp start, Timestamp end, String originSql) {
        String day = "((created_at AT TIME ZONE 'UTC') AT TIME ZONE 'Asia/Baku')::date";
        Map<LocalDate, long[]> perDay = new java.util.HashMap<>();
        jdbc.query("WITH d AS (SELECT DISTINCT anon_id, " + day + " AS day FROM funnel_events WHERE created_at >= ? AND created_at < ?" + originSql + "), "
                + "f AS (SELECT x.anon_id, MIN(x.created_at) AS m FROM funnel_events x WHERE x.created_at < ? "
                + "AND x.anon_id IN (SELECT anon_id FROM d) GROUP BY x.anon_id) "
                + "SELECT d.day, COUNT(*) FILTER (WHERE ((f.m AT TIME ZONE 'UTC') AT TIME ZONE 'Asia/Baku')::date >= d.day) AS n, "
                + "COUNT(*) FILTER (WHERE ((f.m AT TIME ZONE 'UTC') AT TIME ZONE 'Asia/Baku')::date < d.day) AS ret "
                + "FROM d JOIN f ON f.anon_id = d.anon_id GROUP BY d.day", rs -> {
                    perDay.put(rs.getDate("day").toLocalDate(), new long[] {rs.getLong("n"), rs.getLong("ret")});
                }, start, end, end);
        List<Map<String, Object>> rows = new ArrayList<>();
        for (LocalDate d = from; !d.isAfter(to); d = d.plusDays(1)) {
            long[] v = perDay.getOrDefault(d, new long[2]);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("day", d.toString());
            m.put("new", v[0]);
            m.put("returning", v[1]);
            rows.add(m);
        }
        return rows;
    }

    /** Same-definition numbers of one window, for the Fərq strip: current and previous are computed identically. */
    private Map<String, Object> periodCounts(AnalyticsRange r, boolean includeTest) {
        Timestamp a = r.start();
        Timestamp b = r.end();
        String ev = FunnelDeviceService.originSql(null, includeTest);
        String realBiz = includeTest ? "" : " AND NOT COALESCE(b.is_test, FALSE)";
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("devices", jdbc.queryForObject("SELECT COUNT(DISTINCT anon_id) FROM funnel_events WHERE created_at >= ? AND created_at < ?" + ev,
                Long.class, a, b));
        m.put("salonAccounts", jdbc.queryForObject("SELECT COUNT(*) FROM businesses b WHERE b.created_at >= ? AND b.created_at < ?" + realBiz,
                Long.class, a, b));
        m.put("bookings", jdbc.queryForObject("SELECT COUNT(*) FROM appointments x JOIN businesses b ON b.id = x.business_id "
                + "WHERE x.created_at >= ? AND x.created_at < ? AND x.booking_source IN " + CustomerFunnelReportService.CUSTOMER_SOURCES + realBiz,
                Long.class, a, b));
        m.put("failedLogins", jdbc.queryForObject("SELECT COUNT(*) FROM login_attempts WHERE created_at >= ? AND created_at < ?" + ev,
                Long.class, a, b));
        // Money strip: gmv = completed sales of real salons in the window, commission = booqi's settlement commission kept
        // (both AZN, the platform's settlement currency).
        m.put("gmv", jdbc.queryForObject("SELECT COALESCE(SUM(x.total), 0) FROM sales x JOIN businesses b ON b.id = x.business_id "
                + "WHERE x.status = 'COMPLETED' AND x.sale_date >= ? AND x.sale_date <= ?" + realBiz,
                java.math.BigDecimal.class, java.sql.Date.valueOf(r.from()), java.sql.Date.valueOf(r.to())));
        m.put("commission", jdbc.queryForObject("SELECT COALESCE(SUM(x.commission_amount), 0) FROM settlement_items x "
                + "JOIN businesses b ON b.id = x.business_id WHERE x.status <> 'VOID' AND x.created_at >= ? AND x.created_at < ?" + realBiz,
                java.math.BigDecimal.class, a, b));
        m.put("shortLinkClicks", jdbc.queryForObject("SELECT COUNT(*) FROM short_link_clicks WHERE at >= ? AND at < ?" + ev.replace("origin", "origin"),
                Long.class, a, b));
        return m;
    }

    private static Map<String, Object> funnel(List<Step> steps) {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Step s : steps) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("key", s.key());
            m.put("label", s.label());
            m.put("unique", s.unique());
            rows.add(m);
        }
        Map<String, Object> f = new LinkedHashMap<>();
        f.put("steps", rows);
        f.put("stuckAt", stuckAt(steps));
        return f;
    }

    private static Timestamp utc(LocalDate bakuDay) {
        return Timestamp.valueOf(bakuDay.atStartOfDay(FunnelReportService.ZONE).withZoneSameInstant(ZoneOffset.UTC).toLocalDateTime());
    }
}
