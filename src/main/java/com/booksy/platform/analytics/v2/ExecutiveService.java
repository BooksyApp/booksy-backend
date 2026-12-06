package com.booksy.platform.analytics.v2;

import static com.booksy.platform.analytics.v2.AnalyticsDefinitions.COMPLETED_PROBABLE;
import static com.booksy.platform.analytics.v2.V2Support.dbl;
import static com.booksy.platform.analytics.v2.V2Support.map;
import static com.booksy.platform.analytics.v2.V2Support.num;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Service;

/** EXECUTIVE page: north star, targets, week-over-week, state of the business, snapshot trend, concentration. */
@Service
public class ExecutiveService {

    static final String TARGET_LIVE = "analytics.target.live_salons";
    static final String TARGET_BOOKINGS = "analytics.target.bookings";
    static final String TARGET_MONTHLY = "analytics.target.bookings_monthly";
    static final int DEFAULT_LIVE_TARGET = 20;
    static final int DEFAULT_BOOKINGS_TARGET = 100;

    private final V2Support s;
    private final SalonsService salons;
    private final MetricDailyService metrics;
    private final CustomersService customers;

    public ExecutiveService(V2Support support, SalonsService salons, MetricDailyService metrics, CustomersService customers) {
        this.s = support;
        this.salons = salons;
        this.metrics = metrics;
        this.customers = customers;
    }

    private static String bookings(boolean includeTest) {
        return "FROM appointments a JOIN businesses b ON b.id = a.business_id WHERE " + AnalyticsDefinitions.realBooking(includeTest)
                + " AND a.booking_source IN " + AnalyticsDefinitions.ONLINE_SOURCES;
    }

    // ----- north star -----

    public Map<String, Object> northStar(V2Window w0) {
        V2Window w = w0.alignedToWeeks();
        return s.respond("e.northstar", w, "North star: completed (probable) online bookings per ISO week (by visit date): customer-made bookings that took place. " + AnalyticsDefinitions.COMPLETED_BOOKING
                + " Marketplace share = web_marketplace / completed online bookings. " + AnalyticsDefinitions.ONLINE_BOOKING, x -> {
            Map<LocalDate, long[]> byT = new LinkedHashMap<>();
            s.jdbc.query("SELECT date_trunc('week', a.appointment_date)::date AS t, COUNT(*), COUNT(*) FILTER (WHERE a.booking_source = 'web_marketplace') " + bookings(x.includeTest())
                    + " AND " + COMPLETED_PROBABLE + " AND a.appointment_date BETWEEN ? AND ? GROUP BY 1", rs -> {
                        byT.put(rs.getDate(1).toLocalDate(), new long[] {rs.getLong(2), rs.getLong(3)});
                    }, V2Support.sqlDate(x.from()), V2Support.sqlDate(x.to()));
            List<Map<String, Object>> weeks = new ArrayList<>();
            long total = 0;
            long mp = 0;
            for (LocalDate t : x.buckets()) {
                long[] v = byT.getOrDefault(t, new long[2]);
                total += v[0];
                mp += v[1];
                weeks.add(map("t", t.toString(), "completedOnline", v[0], "marketplace", v[1], "marketplaceSharePct", V2Math.pct(v[1], v[0]), "n", v[0]));
            }
            return map("weeks", weeks, "total", map("completedOnline", total, "marketplace", mp, "marketplaceShare", V2Math.rate(mp, total)));
        });
    }

    // ----- targets -----

    Integer targetSetting(String key) {
        List<String> v = s.jdbc.query("SELECT value FROM platform_settings WHERE key = ?", (rs, i) -> rs.getString(1), key);
        if (v.isEmpty() || v.get(0) == null || v.get(0).isBlank()) return null;
        try {
            int n = Integer.parseInt(v.get(0).trim());
            return n > 0 ? n : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    public Map<String, Object> targets(V2Window w) {
        return s.respond("e.targets", w.withWeek(false), "Targets vs actual (window ignored). Live salons: " + AnalyticsDefinitions.LIVE_SALON + " Bookings: all-time real customer-made bookings that are not cancelled. "
                + "Monthly bookings: the same in the current Baku month. Targets come from platform settings analytics.target.live_salons (default " + DEFAULT_LIVE_TARGET + "), analytics.target.bookings (default "
                + DEFAULT_BOOKINGS_TARGET + "), analytics.target.bookings_monthly (no default).", x -> {
            Integer liveT = targetSetting(TARGET_LIVE);
            Integer bkT = targetSetting(TARGET_BOOKINGS);
            Integer moT = targetSetting(TARGET_MONTHLY);
            long live = salons.liveCount(x.includeTest());
            Long all = s.jdbc.queryForObject("SELECT COUNT(*) " + bookings(x.includeTest()) + " AND a.status <> 'CANCELLED'", Long.class);
            LocalDate monthStart = V2Window.today().withDayOfMonth(1);
            Long month = s.jdbc.queryForObject("SELECT COUNT(*) " + bookings(x.includeTest()) + " AND a.status <> 'CANCELLED' AND a.created_at >= ?", Long.class, V2Window.utc(monthStart));
            List<Map<String, Object>> items = new ArrayList<>();
            items.add(target("liveSalons", "Canlı salonlar (ilk 20)", liveT, DEFAULT_LIVE_TARGET, TARGET_LIVE, live));
            items.add(target("bookings", "İlk rezervlər", bkT, DEFAULT_BOOKINGS_TARGET, TARGET_BOOKINGS, all == null ? 0 : all));
            items.add(target("bookingsMonthly", "Aylıq rezervlər", moT, null, TARGET_MONTHLY, month == null ? 0 : month));
            return map("items", items);
        });
    }

    private static Map<String, Object> target(String key, String label, Integer setting, Integer dflt, String settingKey, long actual) {
        Integer t = setting != null ? setting : dflt;
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("key", key);
        m.put("label", label);
        m.put("target", t);
        m.put("actual", actual);
        m.put("pctOfTarget", t == null ? null : Math.min(100.0, V2Math.pct(actual, t) == null ? 0.0 : V2Math.pct(actual, t)));
        m.put("targetKey", settingKey);
        m.put("source", setting != null ? "settings" : "default");
        return m;
    }

    // ----- week over week -----

    private static Map<String, Object> wowRow(String id, String key, String label, String unit, Double cur, Double prev, long nCur, long nPrev) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", id);
        m.put("key", key);
        m.put("label", label);
        m.put("unit", unit);
        m.put("current", cur);
        m.put("previous", prev);
        m.put("deltaPct", V2Math.deltaPct(cur, prev));
        m.put("reliable", nCur >= V2Math.SMALL_N && nPrev >= V2Math.SMALL_N);
        m.put("nCurrent", nCur);
        m.put("nPrevious", nPrev);
        return m;
    }

    /** Raw numbers of one window: [completed, activeCustomers, activeSalons, newCustomers, gmv, completedForGmv, bookers, returning, commission, commissionN]. */
    private double[] windowNumbers(V2Window x) {
        boolean it = x.includeTest();
        double[] r = new double[10];
        Map<String, Object> a = s.jdbc.queryForMap("SELECT COUNT(*) FILTER (WHERE " + COMPLETED_PROBABLE + ") AS completed, COALESCE(SUM(a.price) FILTER (WHERE " + COMPLETED_PROBABLE + "), 0) AS gmv "
                + bookings(it) + " AND a.appointment_date BETWEEN ? AND ?", V2Support.sqlDate(x.from()), V2Support.sqlDate(x.to()));
        r[0] = num(a.get("completed"));
        r[4] = dbl(a.get("gmv")) == null ? 0 : dbl(a.get("gmv"));
        r[5] = r[0];
        Map<String, Object> sal = s.jdbc.queryForMap("SELECT COUNT(DISTINCT a.business_id) AS c FROM appointments a JOIN businesses b ON b.id = a.business_id WHERE " + AnalyticsDefinitions.liveSalon(it)
                + " AND a.booking_source IN " + AnalyticsDefinitions.ONLINE_SOURCES + " AND a.status <> 'CANCELLED' AND a.created_at >= ? AND a.created_at < ?", x.start(), x.end());
        r[2] = num(sal.get("c"));
        r[3] = num(s.jdbc.queryForMap("SELECT COUNT(*) AS c FROM users u WHERE " + AnalyticsDefinitions.customerUser(it) + " AND u.created_at >= ? AND u.created_at < ?", x.start(), x.end()).get("c"));
        Map<String, Object> bk = s.jdbc.queryForMap("WITH f AS (SELECT lower(a.client_email) AS e, MIN(a.created_at) AS first_at FROM appointments a JOIN businesses b ON b.id = a.business_id WHERE "
                + AnalyticsDefinitions.realBooking(it) + " AND a.booking_source IN " + AnalyticsDefinitions.ONLINE_SOURCES + " AND COALESCE(a.client_email, '') <> '' GROUP BY 1) "
                + "SELECT COUNT(*) AS bookers, COUNT(*) FILTER (WHERE first_at < ?) AS returning FROM f WHERE EXISTS (SELECT 1 FROM appointments a2 WHERE lower(a2.client_email) = f.e "
                + "AND a2.booking_source IN " + AnalyticsDefinitions.ONLINE_SOURCES + " AND a2.created_at >= ? AND a2.created_at < ?)", x.start(), x.start(), x.end());
        r[6] = num(bk.get("bookers"));
        r[7] = num(bk.get("returning"));
        Map<String, Object> cm = s.jdbc.queryForMap("SELECT COALESCE(SUM(si.commission_amount), 0) AS c, COUNT(*) AS n FROM settlement_items si JOIN businesses b ON b.id = si.business_id "
                + "WHERE si.created_at >= ? AND si.created_at < ? AND si.gross_amount > 0" + (it ? "" : " AND NOT COALESCE(b.is_test, FALSE)"), x.start(), x.end());
        r[8] = dbl(cm.get("c")) == null ? 0 : dbl(cm.get("c"));
        r[9] = num(cm.get("n"));
        return r;
    }

    private long activeCustomers(V2Window x) {
        String cte = CustomersService.activityCte(x.includeTest());
        Long n = s.jdbc.queryForObject("WITH " + cte + " SELECT COUNT(DISTINCT e) FROM act WHERE d BETWEEN ? AND ?", Long.class, x.start(), x.end(), x.start(), x.end(), x.start(), x.end(),
                V2Support.sqlDate(x.from()), V2Support.sqlDate(x.to()));
        return n == null ? 0 : n;
    }

    public Map<String, Object> wow(V2Window w0) {
        V2Window w = w0.withWeek(false);
        return s.respond("e.wow", w, "Change of the key numbers: the window (range, default 7 days) vs the equal window right before it. delta = (current - previous) / previous, null when previous is 0; reliable only when both windows have n>=10. "
                + "North star = completed (probable) online bookings by visit date. Active customers: " + AnalyticsDefinitions.ACTIVE_CUSTOMER + " Active salons: " + AnalyticsDefinitions.ACTIVE_SALON
                + " Repeat rate = returning bookers / bookers (bookers who also booked online before the window). Net revenue is not measured yet.", x -> {
            V2Window p = x.previous();
            double[] c = windowNumbers(x);
            double[] q = windowNumbers(p);
            long ac = activeCustomers(x);
            long aq = activeCustomers(p);
            List<Map<String, Object>> rows = new ArrayList<>();
            rows.add(wowRow("EXE-01", "northStar", "Baş tutmuş onlayn rezervlər", "count", c[0], q[0], (long) c[0], (long) q[0]));
            rows.add(wowRow("EXE-06", "activeCustomers", "Aktiv müştərilər", "count", (double) ac, (double) aq, ac, aq));
            rows.add(wowRow("EXE-07", "activeSalons", "Aktiv salonlar", "count", c[2], q[2], (long) c[2], (long) q[2]));
            rows.add(wowRow("CUS-01", "newCustomers", "Yeni müştərilər", "count", c[3], q[3], (long) c[3], (long) q[3]));
            rows.add(wowRow("BKG-22", "gmv", "Rezerv GMV (AZN)", "azn", V2Math.round2(c[4]), V2Math.round2(q[4]), (long) c[5], (long) q[5]));
            rows.add(wowRow("CUS-12", "repeatRate", "Təkrar faizi", "pct", V2Math.pct((long) c[7], (long) c[6]), V2Math.pct((long) q[7], (long) q[6]), (long) c[6], (long) q[6]));
            rows.add(wowRow("REV-03", "commission", "Komissiya (AZN)", "azn", V2Math.round2(c[8]), V2Math.round2(q[8]), (long) c[9], (long) q[9]));
            rows.add(wowRow("REV-04", "netRevenue", "Net gəlir", "azn", null, null, 0, 0));
            return map("rows", rows);
        }, List.of("netRevenue ölçülmür (W6: abunə + reklam + SMS − geri qaytarmalar lazımdır)."));
    }

    // ----- summary -----

    public Map<String, Object> summary(V2Window w0) {
        V2Window w = w0.withWeek(false);
        return s.respond("e.summary", w, "State of the business: salons by state (" + AnalyticsDefinitions.LIVE_SALON + "), customers, online bookings of the window, open support and inbox work, pipeline stages. "
                + "headline = auto-written sentences in Azerbaijani.", x -> {
            boolean it = x.includeTest();
            Map<String, Long> byState = salons.salonsByState(it);
            long live = byState.getOrDefault("LIVE", 0L);
            long bookable = salons.bookableCount(it);
            long approved = live + byState.getOrDefault("APPROVED_NOT_LIVE", 0L);
            long pending = byState.getOrDefault("PENDING", 0L);
            long suspended = byState.getOrDefault("SUSPENDED", 0L);
            Map<String, Object> cust = s.jdbc.queryForMap("SELECT COUNT(*) AS total, COUNT(*) FILTER (WHERE u.created_at >= ? AND u.created_at < ?) AS new FROM users u WHERE " + AnalyticsDefinitions.customerUser(it),
                    x.start(), x.end());
            V2Window d7 = new V2Window(V2Window.today().minusDays(6), V2Window.today(), it, false, false, true);
            V2Window d30 = new V2Window(V2Window.today().minusDays(29), V2Window.today(), it, false, false, true);
            long a7 = activeCustomers(d7);
            long a30 = activeCustomers(d30);
            Map<String, Object> bk = s.jdbc.queryForMap("SELECT COUNT(*) FILTER (WHERE a.created_at >= ? AND a.created_at < ?) AS online, COUNT(*) FILTER (WHERE " + COMPLETED_PROBABLE
                    + " AND a.appointment_date BETWEEN ? AND ?) AS completed, COALESCE(SUM(a.price) FILTER (WHERE " + COMPLETED_PROBABLE + " AND a.appointment_date BETWEEN ? AND ?), 0) AS gmv "
                    + bookings(it), x.start(), x.end(), V2Support.sqlDate(x.from()), V2Support.sqlDate(x.to()), V2Support.sqlDate(x.from()), V2Support.sqlDate(x.to()));
            Map<String, Long> inbox = metrics.openInboxByType();
            long inboxTotal = 0;
            for (long v : inbox.values()) inboxTotal += v;
            Map<String, Object> pipe = new LinkedHashMap<>();
            s.jdbc.query("SELECT stage, COUNT(*) AS c FROM pipeline_leads GROUP BY stage ORDER BY stage", rs -> {
                pipe.put(rs.getString("stage"), rs.getLong("c"));
            });
            long tickets = metrics.openTickets();
            Integer liveTarget = targetSetting(TARGET_LIVE);
            int lt = liveTarget == null ? DEFAULT_LIVE_TARGET : liveTarget;
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("asOf", java.time.ZonedDateTime.now(V2Window.ZONE).toOffsetDateTime().toString());
            out.put("salons", map("approved", approved, "live", live, "bookable", bookable, "pendingApproval", pending, "suspended", suspended, "byState", byState));
            out.put("customers", map("total", num(cust.get("total")), "new", num(cust.get("new")), "active7d", a7, "active30d", a30));
            out.put("bookings", map("online", num(bk.get("online")), "completed", num(bk.get("completed")), "gmv", V2Math.round2(dbl(bk.get("gmv")) == null ? 0 : dbl(bk.get("gmv")))));
            out.put("support", map("openTickets", tickets, "openInbox", inboxTotal, "openInboxByType", inbox));
            out.put("pipeline", map("byStage", pipe));
            out.put("headline", ExecutiveHeadline.build(live, lt, bookable, pending, num(bk.get("completed")), num(bk.get("online")), num(cust.get("new")), a7, tickets, inboxTotal, x.days()));
            return out;
        });
    }

    // ----- trend -----

    public Map<String, Object> trend(String metric, V2Window w) {
        List<Map<String, Object>> available = metrics.available();
        if (metric != null && !metric.isBlank()) {
            boolean known = available.stream().anyMatch(a -> metric.equals(a.get("metric")));
            if (!known) throw new IllegalArgumentException("naməlum metric: " + metric);
        }
        // no cache: snapshot rows are cheap and the first-day state must show immediately
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("from", w.from().toString());
        out.put("to", w.to().toString());
        out.put("timezone", "Asia/Baku");
        out.put("definition", "State trend from the nightly metric_daily snapshot (00:20 Baku). There is no backfill: a series starts the day the snapshot first ran; before it there is no history. A day where the value could not be computed is null.");
        Map<String, Object> data = new LinkedHashMap<>();
        if (metric != null && !metric.isBlank()) {
            data.put("metric", metric);
            data.put("label", MetricDailyService.label(metric));
            data.put("firstSnapshot", metrics.firstSnapshot(metric));
            data.put("series", metrics.series(metric, w.from(), w.to()));
        }
        data.put("available", available);
        out.put("data", data);
        if (w.compare() && metric != null && !metric.isBlank()) {
            V2Window p = w.previous();
            out.put("previous", map("series", metrics.series(metric, p.from(), p.to())));
        }
        return out;
    }

    // ----- concentration -----

    public Map<String, Object> concentration(V2Window w) {
        return s.respond("e.concentration", w, "Concentration risk: share of online bookings (not cancelled, created in the window) of the top salon and of the top 5 salons. warning when one salon gives more than 40% of the bookings "
                + "and there are at least 10 bookings. " + AnalyticsDefinitions.ONLINE_BOOKING, x -> {
            List<Map<String, Object>> rows = s.jdbc.queryForList("SELECT b.public_id::text AS sid, b.name AS name, COUNT(*) AS c " + bookings(x.includeTest())
                    + " AND a.status <> 'CANCELLED' AND a.created_at >= ? AND a.created_at < ? GROUP BY b.id, b.public_id, b.name ORDER BY c DESC, b.name", x.start(), x.end());
            long total = 0;
            for (Map<String, Object> r : rows) total += num(r.get("c"));
            List<Map<String, Object>> top = new ArrayList<>();
            long top5 = 0;
            for (int i = 0; i < rows.size() && i < 5; i++) {
                Map<String, Object> r = rows.get(i);
                top5 += num(r.get("c"));
                top.add(map("salonId", r.get("sid"), "name", r.get("name"), "bookings", num(r.get("c")), "sharePct", V2Math.pct(num(r.get("c")), total)));
            }
            long first = rows.isEmpty() ? 0 : num(rows.get(0).get("c"));
            boolean warn = total >= V2Math.SMALL_N && first * 100.0 / total > 40.0;
            return map("top", top, "top5Share", V2Math.rate(top5, total), "topSalonShare", V2Math.rate(first, total), "warning", warn,
                    "warningSalon", warn ? map("salonId", rows.get(0).get("sid"), "name", rows.get(0).get("name")) : null);
        });
    }
}
