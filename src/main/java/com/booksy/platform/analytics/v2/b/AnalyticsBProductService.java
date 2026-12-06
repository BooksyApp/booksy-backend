package com.booksy.platform.analytics.v2.b;

import static com.booksy.platform.analytics.v2.b.AnalyticsBKit.bucket;
import static com.booksy.platform.analytics.v2.b.AnalyticsBKit.day;
import static com.booksy.platform.analytics.v2.b.AnalyticsBKit.map;
import static com.booksy.platform.analytics.v2.b.AnalyticsBKit.n;
import static com.booksy.platform.analytics.v2.b.AnalyticsBKit.realBiz;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Service;

import com.booksy.platform.analytics.v2.V2Window;

/** Product and search panels (domain 9): searches, session funnel and depth, feature usage, notifications, app versions, adoption. */
@Service
public class AnalyticsBProductService {

    /** Real traffic of the funnel: no GOOGLE/APPLE review traffic and no TEST devices unless includeTest. */
    static final String EV = " AND (? OR origin IS NULL OR origin NOT IN ('GOOGLE', 'APPLE', 'TEST'))";
    private static final String PAGES = "('landing_view', 'search_view', 'salon_view')";

    private final AnalyticsBKit kit;

    public AnalyticsBProductService(AnalyticsBKit kit) {
        this.kit = kit;
    }

    // ----- searches -----

    public Map<String, Object> searches(AnalyticsBCtx c) {
        var w = c.w();
        String base = "FROM search_log WHERE at >= ? AND at < ?" + EV;
        Object[] a = {w.start(), w.end(), c.test()};
        Map<String, Object> r = kit.jdbc().queryForMap("SELECT COUNT(*) AS total, COUNT(*) FILTER (WHERE results = 0) AS none, COALESCE(AVG(results), 0) AS avg " + base, a);
        List<Map<String, Object>> series = kit.series(c, "SELECT " + bucket(day("at"), c.grain()) + " AS t, COUNT(*) AS v, COUNT(*) FILTER (WHERE results = 0) AS noResult " + base + " GROUP BY 1", a, "v", "noResult");
        List<Map<String, Object>> top = new ArrayList<>();
        for (Map<String, Object> x : kit.rows("SELECT query_norm AS q, COUNT(*) AS cnt, ROUND(AVG(results)::numeric, 1) AS avg_results " + base + " GROUP BY 1 ORDER BY 2 DESC, 1 LIMIT 20", a)) {
            top.add(map("query", x.get("q"), "count", n(x.get("cnt")), "avgResults", AnalyticsBKit.d(x.get("avg_results"))));
        }
        List<Map<String, Object>> none = new ArrayList<>();
        for (Map<String, Object> x : kit.rows("SELECT query_norm AS q, COUNT(*) AS cnt " + base + " AND results = 0 GROUP BY 1 ORDER BY 2 DESC, 1 LIMIT 20", a)) {
            none.add(map("query", x.get("q"), "count", n(x.get("cnt"))));
        }
        if (w.from().isBefore(V2Window.today().minusDays(30))) c.note("search_log keeps 30 days: older days of this window are empty, not zero searches.");
        long total = n(r.get("total"));
        return map("total", total, "noResult", n(r.get("none")), "noResultRate", AnalyticsBStats.rate(n(r.get("none")), total),
                "avgResults", total == 0 ? null : AnalyticsBStats.round1(AnalyticsBKit.d(r.get("avg"))), "series", series, "top", top, "noResultTop", none);
    }

    // ----- session funnel and depth -----

    private static final String[][] STEPS = {
        {"landing_view", "Ana səhifə"}, {"search_view", "Axtarış"}, {"salon_view", "Salon səhifəsi"}, {"slot_selected", "Vaxt seçildi"},
        {"checkout_started", "Rezerv təsdiqi"}, {"booking_created", "Rezerv yaradıldı"}};

    public Map<String, Object> funnel(AnalyticsBCtx c) {
        var w = c.w();
        List<Map<String, Object>> steps = new ArrayList<>();
        for (String[] s : STEPS) {
            Map<String, Object> r = kit.jdbc().queryForMap("SELECT COUNT(DISTINCT session_id) AS sessions, COUNT(DISTINCT anon_id) AS devices FROM funnel_events "
                    + "WHERE app = 'web_customer' AND event = ? AND session_id IS NOT NULL AND created_at >= ? AND created_at < ?" + EV, s[0], w.start(), w.end(), c.test());
            steps.add(map("key", s[0], "label", s[1], "sessions", n(r.get("sessions")), "devices", n(r.get("devices"))));
        }
        Long searches = kit.jdbc().queryForObject("SELECT COUNT(*) FROM search_log WHERE at >= ? AND at < ?" + EV, Long.class, w.start(), w.end(), c.test());
        c.note("Session funnel covers the customer web (session_id); the customer apps send no session id. Searches are counted from search_log and cannot be tied to a session, so search to salon click-through is not measured.");
        return map("steps", steps, "searches", searches == null ? 0 : searches);
    }

    public Map<String, Object> sessions(AnalyticsBCtx c) {
        var w = c.w();
        String cte = "WITH s AS (SELECT session_id, MIN(created_at) AS st, COUNT(*) AS evs, COUNT(*) FILTER (WHERE event IN " + PAGES + ") AS pages FROM funnel_events "
                + "WHERE app = 'web_customer' AND session_id IS NOT NULL AND created_at >= ? AND created_at < ?" + EV + " GROUP BY session_id) ";
        Object[] a = {w.start(), w.end(), c.test()};
        Map<String, Object> r = kit.jdbc().queryForMap(cte + "SELECT COUNT(*) AS sessions, COALESCE(AVG(pages), 0) AS avg_depth, COALESCE(percentile_cont(0.5) WITHIN GROUP (ORDER BY pages), 0) AS med, "
                + "COUNT(*) FILTER (WHERE evs = 1) AS bounce, COUNT(*) FILTER (WHERE pages <= 1) AS d1, COUNT(*) FILTER (WHERE pages BETWEEN 2 AND 3) AS d2, "
                + "COUNT(*) FILTER (WHERE pages BETWEEN 4 AND 6) AS d3, COUNT(*) FILTER (WHERE pages >= 7) AS d4 FROM s", a);
        List<Map<String, Object>> hist = new ArrayList<>();
        String[] labels = {"1", "2_3", "4_6", "7plus"};
        for (int i = 0; i < 4; i++) hist.add(map("bucket", labels[i], "count", n(r.get("d" + (i + 1)))));
        List<Map<String, Object>> series = kit.series(c, cte.replace("WITH s AS", "WITH s AS") + "SELECT " + bucket(day("st"), c.grain()) + " AS t, COUNT(*) AS v, COALESCE(AVG(pages), 0) AS avg_depth FROM s GROUP BY 1", a, "v", "avg_depth");
        for (Map<String, Object> row : series) {
            row.put("sessions", row.get("v"));
            Object ad = row.remove("avg_depth");
            row.put("avgDepth", n(row.get("v")) == 0 ? null : AnalyticsBStats.round1(AnalyticsBKit.d(ad)));
        }
        long sessions = n(r.get("sessions"));
        return map("sessions", sessions, "avgDepth", sessions == 0 ? null : AnalyticsBStats.round1(AnalyticsBKit.d(r.get("avg_depth"))),
                "medianDepth", sessions == 0 ? null : AnalyticsBKit.d(r.get("med")), "histogram", hist, "series", series, "bounce", AnalyticsBStats.rate(n(r.get("bounce")), sessions));
    }

    // ----- feature usage -----

    private long count(String sql, Object... args) {
        Long v = kit.jdbc().queryForObject(sql, Long.class, args);
        return v == null ? 0 : v;
    }

    public Map<String, Object> featureUsage(AnalyticsBCtx c) {
        var w = c.w();
        Object[] win = {w.start(), w.end(), c.test()};
        List<Map<String, Object>> customer = new ArrayList<>();
        customer.add(map("feature", "favourites", "users", count("SELECT COUNT(DISTINCT lower(f.user_email)) FROM client_favorites f JOIN users u ON lower(u.email) = lower(f.user_email) "
                + "WHERE f.created_at >= ? AND f.created_at < ? AND (? OR NOT COALESCE(u.is_test, FALSE))", win)));
        customer.add(map("feature", "waitlist", "users", count("SELECT COUNT(DISTINCT lower(x.client_email)) FROM waitlist_entries x JOIN businesses b ON b.id = x.business_id "
                + "WHERE NOT COALESCE(x.added_by_salon, FALSE) AND x.created_at >= ? AND x.created_at < ?" + realBiz("b"), win)));
        customer.add(map("feature", "memberships", "users", count("SELECT COUNT(DISTINCT m.client_id) FROM client_memberships m JOIN memberships ms ON ms.id = m.membership_id JOIN businesses b ON b.id = ms.business_id "
                + "WHERE m.started_at >= ? AND m.started_at < ?" + realBiz("b"), win)));
        customer.add(map("feature", "packages", "users", count("SELECT COUNT(DISTINCT cp.client_id) FROM client_packages cp JOIN service_packages sp ON sp.id = cp.package_id JOIN businesses b ON b.id = sp.business_id "
                + "WHERE cp.purchased_at >= ? AND cp.purchased_at < ?" + realBiz("b"), win)));
        customer.add(map("feature", "loyaltyCards", "users", count("SELECT COUNT(DISTINCT lc.client_id) FROM client_loyalty_cards lc JOIN loyalty_cards c2 ON c2.id = lc.card_id JOIN businesses b ON b.id = c2.business_id "
                + "WHERE lc.joined_at >= ? AND lc.joined_at < ?" + realBiz("b"), win)));
        customer.add(map("feature", "giftCardBuyers", "users", count("SELECT COUNT(DISTINCT lower(o.buyer_email)) FROM gift_card_orders o JOIN businesses b ON b.id = o.business_id "
                + "WHERE o.paid_at >= ? AND o.paid_at < ?" + realBiz("b"), win)));
        customer.add(map("feature", "reviews", "users", count("SELECT COUNT(DISTINCT rv.user_id) FROM reviews rv JOIN businesses b ON b.id = rv.business_id WHERE rv.created_at >= ? AND rv.created_at < ?" + realBiz("b"), win)));
        customer.add(map("feature", "referrals", "users", count("SELECT COUNT(DISTINCT pr.referrer_user_id) FROM platform_referrals pr JOIN users u ON u.id = pr.referrer_user_id "
                + "WHERE pr.created_at >= ? AND pr.created_at < ? AND (? OR NOT COALESCE(u.is_test, FALSE))", win)));

        long base = count("SELECT COUNT(*) FROM businesses b WHERE b.approval_status = 'APPROVED' AND b.suspended_at IS NULL" + realBiz("b"), c.test());
        List<Map<String, Object>> salon = new ArrayList<>();
        String[][] sw = {
            {"sales", "SELECT COUNT(DISTINCT x.business_id) FROM sales x JOIN businesses b ON b.id = x.business_id WHERE x.sale_date >= ? AND x.sale_date <= ?"},
            {"cashDrawer", "SELECT COUNT(DISTINCT x.business_id) FROM cash_drawer_sessions x JOIN businesses b ON b.id = x.business_id WHERE x.opened_at >= ? AND x.opened_at < ?"},
            {"stock", "SELECT COUNT(DISTINCT x.business_id) FROM stock_movements x JOIN businesses b ON b.id = x.business_id WHERE x.created_at >= ? AND x.created_at < ?"},
            {"payroll", "SELECT COUNT(DISTINCT x.business_id) FROM payroll_runs x JOIN businesses b ON b.id = x.business_id WHERE x.created_at >= ? AND x.created_at < ?"},
            {"campaigns", "SELECT COUNT(DISTINCT x.business_id) FROM marketing_campaigns x JOIN businesses b ON b.id = x.business_id WHERE x.created_at >= ? AND x.created_at < ?"},
            {"memberships", "SELECT COUNT(DISTINCT x.business_id) FROM memberships x JOIN businesses b ON b.id = x.business_id WHERE x.created_at >= ? AND x.created_at < ?"},
            {"giftCards", "SELECT COUNT(DISTINCT x.business_id) FROM gift_cards x JOIN businesses b ON b.id = x.business_id WHERE x.created_at >= ? AND x.created_at < ?"},
            {"promoCodes", "SELECT COUNT(DISTINCT x.business_id) FROM promo_codes x JOIN businesses b ON b.id = x.business_id WHERE x.created_at >= ? AND x.created_at < ?"},
            {"loyalty", "SELECT COUNT(DISTINCT a.business_id) FROM loyalty_ledger x JOIN loyalty_accounts a ON a.id = x.account_id JOIN businesses b ON b.id = a.business_id WHERE x.created_at >= ? AND x.created_at < ?"},
            {"waitlistBySalon", "SELECT COUNT(DISTINCT x.business_id) FROM waitlist_entries x JOIN businesses b ON b.id = x.business_id WHERE x.added_by_salon AND x.created_at >= ? AND x.created_at < ?"},
        };
        for (String[] f : sw) {
            long used = f[0].equals("sales") ? count(f[1] + realBiz("b"), java.sql.Date.valueOf(w.from()), java.sql.Date.valueOf(w.to()), c.test()) : count(f[1] + realBiz("b"), win);
            salon.add(map("feature", f[0], "scope", "window", "salons", used, "share", AnalyticsBStats.rate(used, base)));
        }
        String[][] now = {
            {"calendarFeeds", "SELECT COUNT(DISTINCT s.business_id) FROM calendar_feed_tokens t JOIN staff s ON s.id = t.staff_id JOIN businesses b ON b.id = s.business_id WHERE TRUE"},
            {"apiKeys", "SELECT COUNT(DISTINCT x.business_id) FROM api_keys x JOIN businesses b ON b.id = x.business_id WHERE x.revoked_at IS NULL"},
            {"integrations", "SELECT COUNT(DISTINCT x.business_id) FROM business_integrations x JOIN businesses b ON b.id = x.business_id WHERE x.enabled"},
            {"webhooks", "SELECT COUNT(DISTINCT x.business_id) FROM webhook_endpoints x JOIN businesses b ON b.id = x.business_id WHERE x.active"},
        };
        for (String[] f : now) {
            long used = count(f[1] + realBiz("b"), c.test());
            salon.add(map("feature", f[0], "scope", "now", "salons", used, "share", AnalyticsBStats.rate(used, base)));
        }
        c.note("Customer users are distinct people (e-mail or user id) who used the feature in the window; salon share = salons using it / approved, not suspended salons. Scope 'now' features are configuration state, not window activity.");
        return map("customer", customer, "salon", salon, "salonBase", base);
    }

    // ----- notifications -----

    public Map<String, Object> notifications(AnalyticsBCtx c) {
        var w = c.w();
        String nl = "FROM notification_log nl LEFT JOIN appointments ap ON ap.id = nl.booking_id LEFT JOIN businesses b ON b.id = ap.business_id WHERE nl.created_at >= ? AND nl.created_at < ?" + realBiz("b");
        Object[] a = {w.start(), w.end(), c.test()};
        List<Map<String, Object>> matrix = new ArrayList<>();
        for (Map<String, Object> x : kit.rows("SELECT nl.channel, nl.type, COUNT(*) FILTER (WHERE nl.status = 'SENT') AS sent, COUNT(*) FILTER (WHERE nl.status = 'FAILED') AS failed " + nl
                + " GROUP BY 1, 2 ORDER BY COUNT(*) DESC, 1, 2 LIMIT 200", a)) {
            long s = n(x.get("sent"));
            long f = n(x.get("failed"));
            matrix.add(map("channel", x.get("channel"), "type", x.get("type"), "sent", s, "failed", f, "rate", AnalyticsBStats.rate(s, s + f)));
        }
        List<Map<String, Object>> series = kit.series(c, "SELECT " + bucket(day("nl.created_at"), c.grain()) + " AS t, COUNT(*) FILTER (WHERE nl.status = 'SENT') AS sent, COUNT(*) FILTER (WHERE nl.status = 'FAILED') AS failed " + nl + " GROUP BY 1",
                a, "sent", "failed");
        Map<String, Object> rm = kit.jdbc().queryForMap("SELECT COUNT(*) FILTER (WHERE r.status = 'SENT') AS sent, COUNT(*) FILTER (WHERE r.status IN ('SENT', 'FAILED')) AS total FROM reminder_deliveries r "
                + "JOIN appointments ap ON ap.id = r.booking_id JOIN businesses b ON b.id = ap.business_id WHERE r.created_at >= ? AND r.created_at < ?" + realBiz("b"), a);
        Map<String, Object> ib = kit.jdbc().queryForMap("SELECT COUNT(*) FILTER (WHERE read_at IS NOT NULL) AS read, COUNT(*) AS total FROM inbox_notifications WHERE created_at >= ? AND created_at < ?", w.start(), w.end());
        return map("matrix", matrix, "series", series, "reminders", map("sent", n(rm.get("sent")), "total", n(rm.get("total")), "rate", AnalyticsBStats.rate(n(rm.get("sent")), n(rm.get("total")))),
                "inboxRead", AnalyticsBStats.rate(n(ib.get("read")), n(ib.get("total"))));
    }

    // ----- versions, adoption -----

    /** Compares dotted versions numerically ("1.10.2" > "1.9"); non-numeric parts compare as 0. */
    static int compareVersions(String a, String b) {
        String[] x = a.split("[.\\-+]");
        String[] y = b.split("[.\\-+]");
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            int xi = i < x.length ? num(x[i]) : 0;
            int yi = i < y.length ? num(y[i]) : 0;
            if (xi != yi) return Integer.compare(xi, yi);
        }
        return 0;
    }

    private static int num(String s) {
        try {
            return Integer.parseInt(s.replaceAll("[^0-9]", ""));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /** Per app: devices by version and the share of devices not on the newest seen version. Pure (tested). */
    static List<Map<String, Object>> versionShares(Map<String, Map<String, Long>> byApp) {
        List<Map<String, Object>> apps = new ArrayList<>();
        for (var e : byApp.entrySet()) {
            long total = e.getValue().values().stream().mapToLong(Long::longValue).sum();
            String latest = e.getValue().keySet().stream().max(AnalyticsBProductService::compareVersions).orElse(null);
            List<Map<String, Object>> versions = new ArrayList<>();
            e.getValue().entrySet().stream().sorted((p, q) -> compareVersions(q.getKey(), p.getKey())).forEach(v ->
                    versions.add(map("version", v.getKey(), "devices", v.getValue(), "share", AnalyticsBStats.pct(v.getValue(), total))));
            long outdated = latest == null ? 0 : total - e.getValue().get(latest);
            apps.add(map("app", e.getKey(), "devices", total, "latest", latest, "versions", versions, "outdatedShare", AnalyticsBStats.rate(outdated, total)));
        }
        apps.sort(Comparator.comparing(m -> String.valueOf(m.get("app"))));
        return apps;
    }

    public Map<String, Object> versions(AnalyticsBCtx c) {
        Map<String, Map<String, Long>> byApp = new LinkedHashMap<>();
        for (Map<String, Object> r : kit.rows("SELECT app, app_version, COUNT(DISTINCT anon_id) AS devices FROM funnel_events WHERE created_at >= now() - interval '7 days' AND app_version IS NOT NULL AND app_version <> ''" + EV
                + " GROUP BY 1, 2", c.test())) {
            byApp.computeIfAbsent(String.valueOf(r.get("app")), k -> new LinkedHashMap<>()).put(String.valueOf(r.get("app_version")), n(r.get("devices")));
        }
        c.note("Last 7 days regardless of the range; devices are anonymous ids. The customer web has no app version.");
        return map("apps", versionShares(byApp));
    }

    public Map<String, Object> adoption(AnalyticsBCtx c) {
        var w = c.w();
        Map<String, Object> ob = kit.jdbc().queryForMap("SELECT COUNT(*) FILTER (WHERE b.onboarding_completed) AS done, COUNT(*) AS total FROM businesses b WHERE b.created_at >= ? AND b.created_at < ?" + realBiz("b"),
                w.start(), w.end(), c.test());
        Long tokens = kit.jdbc().queryForObject("SELECT COUNT(*) FROM device_tokens WHERE active", Long.class);
        Map<String, Object> fl = kit.jdbc().queryForMap("SELECT COUNT(*) AS total, COUNT(*) FILTER (WHERE enabled) AS enabled FROM feature_flags");
        return map("onboardingStuck", kit.keyCounts("SELECT COALESCE(b.onboarding_step, '?') AS k, COUNT(*) AS c FROM businesses b WHERE NOT COALESCE(b.onboarding_completed, FALSE) AND b.approval_status <> 'REJECTED'"
                        + realBiz("b") + " GROUP BY 1 ORDER BY 2 DESC LIMIT 20", c.test()),
                "completed", AnalyticsBStats.rate(n(ob.get("done")), n(ob.get("total"))),
                "locale", kit.keyCounts("SELECT COALESCE(u.preferred_locale, '?') AS k, COUNT(*) AS c FROM users u WHERE u.role = 'CUSTOMER' AND u.deleted_at IS NULL AND (? OR NOT COALESCE(u.is_test, FALSE)) GROUP BY 1 ORDER BY 2 DESC", c.test()),
                "pushTokens", map("active", tokens == null ? 0 : tokens, "byPlatform", kit.keyCounts("SELECT COALESCE(platform, '?') AS k, COUNT(*) AS c FROM device_tokens WHERE active GROUP BY 1 ORDER BY 2 DESC")),
                "flags", map("total", n(fl.get("total")), "enabled", n(fl.get("enabled"))));
    }
}
