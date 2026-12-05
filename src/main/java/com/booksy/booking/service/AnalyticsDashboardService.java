package com.booksy.booking.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * The hub's Reports dashboard (HUB-V3, 2026-11-19): every figure a salon owner reads first,
 * for one period and the period before it, in one call.
 *
 * <p>Rules every query here keeps:
 *
 * <ul>
 *   <li>Salon-scoped: each statement filters {@code business_id = ?} first (the tenant filter
 *       has already checked the caller may read this salon).
 *   <li>Date-bounded on {@code (business_id, appointment_date)} / {@code (business_id,
 *       sale_date)} (V133 indexes). History is looked up at most {@link #LOOKBACK_DAYS} back,
 *       never over the salon's whole past.
 *   <li>Visits are counted once ({@link VisitCounting}); money is summed over every segment
 *       (each carries its own share) or taken from completed sales, net of tips, as Overview.
 * </ul>
 */
@Service
public class AnalyticsDashboardService {

    /** How far back "has this client been here before" looks. */
    static final int LOOKBACK_DAYS = 730;
    /** A visit is "rebooked" when the client's next booking was made within this many days of it. */
    static final int REBOOK_WINDOW_DAYS = 7;
    /** How far ahead a rebooked visit may be dated. */
    static final int REBOOK_HORIZON_DAYS = 180;
    static final int COHORT_MONTHS = 6;

    /** One client across bookings: the client record, else email, else phone digits. */
    static final String CLIENT_KEY = "COALESCE('c:' || NULLIF(a.client_id, 0)::text, "
            + "'e:' || NULLIF(LOWER(TRIM(a.client_email)), ''), "
            + "'p:' || NULLIF(regexp_replace(COALESCE(a.client_phone, ''), '[^0-9]', '', 'g'), ''))";

    private final JdbcTemplate jdbc;
    private final AnalyticsService analytics;

    public AnalyticsDashboardService(JdbcTemplate jdbc, AnalyticsService analytics) {
        this.jdbc = jdbc;
        this.analytics = analytics;
    }

    public Map<String, Object> getDashboard(int businessId, LocalDate startDate, LocalDate endDate, String timezone) {
        ZoneId tz;
        try {
            tz = ZoneId.of(timezone);
        } catch (Exception e) {
            tz = ZoneId.of("UTC");
        }
        LocalDate end = endDate != null ? endDate : LocalDate.now(tz);
        LocalDate start = startDate != null ? startDate : end.minusDays(29);
        if (start.isAfter(end)) start = end;
        // At most a year per request: every query below is bounded by this window.
        if (ChronoUnit.DAYS.between(start, end) > 366) start = end.minusDays(366);
        long days = ChronoUnit.DAYS.between(start, end) + 1;
        LocalDate prevEnd = start.minusDays(1);
        LocalDate prevStart = prevEnd.minusDays(days - 1);

        Map<String, Object> cur = periodFigures(businessId, start, end, timezone);
        Map<String, Object> prev = periodFigures(businessId, prevStart, prevEnd, timezone);

        Map<String, Object> kpis = new LinkedHashMap<>();
        for (String k : List.of("revenue", "expectedRevenue", "bookings", "averageTicket", "clients", "newClients", "returningClients",
                "rebookingRate", "noShowRate", "cancellationRate", "utilization", "onlineShare")) {
            kpis.put(k, Map.of("value", cur.get(k), "previous", prev.get(k)));
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("period", Map.of("start", start.toString(), "end", end.toString()));
        out.put("previousPeriod", Map.of("start", prevStart.toString(), "end", prevEnd.toString()));
        out.put("kpis", kpis);
        // FG-W5-02: chair renters' takings, shown on their own; every figure above leaves them out.
        out.put("renterRevenue", round2(num(jdbc.queryForObject(
                "SELECT COALESCE(SUM(s.total - COALESCE(s.tip_amount, 0)), 0) FROM renter_sales s "
                        + "WHERE s.business_id = ? AND s.sale_date BETWEEN ? AND ? AND s.status = 'COMPLETED'",
                java.math.BigDecimal.class, businessId, start, end))));
        out.put("sources", cur.get("sources"));
        out.put("previousSources", prev.get("sources"));
        out.put("revenueTrend", revenueTrend(businessId, start, end, prevStart, prevEnd));
        out.put("topServices", topServices(businessId, start, end));
        out.put("staff", cur.get("staff"));
        out.put("heatmap", heatmap(businessId, start, end));
        out.put("cohorts", cohorts(businessId, end));
        return out;
    }

    // ── one period's headline figures ───────────────────────────────────────

    Map<String, Object> periodFigures(int businessId, LocalDate start, LocalDate end, String timezone) {
        Map<String, Object> m = new HashMap<>();

        Map<String, Object> money = jdbc.queryForMap(
                "SELECT COALESCE(SUM(s.total - COALESCE(s.tip_amount, 0)), 0) AS revenue, COUNT(*) AS sales "
                        + "FROM salon_sales s WHERE s.business_id = ? AND s.sale_date BETWEEN ? AND ? AND s.status = 'COMPLETED'",
                businessId, start, end);
        double revenue = num(money.get("revenue"));
        long sales = whole(money.get("sales"));
        m.put("revenue", round2(revenue));
        m.put("averageTicket", sales > 0 ? round2(revenue / sales) : 0.0);

        // "revenue" above is money actually taken (a recorded sale). Bookings that are on the
        // calendar but not paid yet (upcoming, or finished without a payment) are shown beside
        // it as expectedRevenue, so a salon with a full diary never reads a flat 0.
        m.put("expectedRevenue", round2(num(jdbc.queryForObject(
                "SELECT COALESCE(SUM(a.price), 0) FROM salon_appointments a "
                        + "WHERE a.business_id = ? AND a.appointment_date BETWEEN ? AND ? "
                        + "AND a.status NOT IN ('CANCELLED', 'NO_SHOW') AND COALESCE(a.payment_status, 'PENDING') NOT IN ('PAID', 'REFUNDED', 'WAIVED')",
                java.math.BigDecimal.class, businessId, start, end))));

        // Booked visits, cancellation and no-show rates: AnalyticsService.getBookings' own
        // query, so the dashboard and the Bookings report can never disagree.
        Map<String, Object> b = analytics.getBookings(businessId, start, end, timezone);
        long total = whole(b.get("totalBookings"));
        long cancelled = whole(b.get("cancelledBookings"));
        m.put("bookings", Math.max(0, total - cancelled));
        m.put("cancellationRate", round1(num(b.get("cancellationRate"))));
        m.put("noShowRate", round1(num(b.get("noShowRate"))));

        // Channels, visits counted once, cancelled left out.
        List<Map<String, Object>> src = jdbc.queryForList(
                "SELECT CASE WHEN a.booking_source IN ('web_marketplace', 'app_ios', 'app_android') THEN 'marketplace' "
                        + "WHEN a.booking_source = 'widget' THEN 'widget' "
                        + "WHEN a.booking_source IN ('web', 'web_link', 'qr') THEN 'link' "
                        + "WHEN a.booking_source IN ('api', 'import') THEN 'other' "
                        + "ELSE 'hub' END AS source, COUNT(*) AS bookings "
                        + "FROM salon_appointments a WHERE a.business_id = ? AND a.appointment_date BETWEEN ? AND ? "
                        + "AND a.status <> 'CANCELLED' AND " + VisitCounting.ONCE_A + " GROUP BY 1",
                businessId, start, end);
        Map<String, Long> bySource = new LinkedHashMap<>();
        for (String s : List.of("marketplace", "widget", "link", "hub", "other")) bySource.put(s, 0L);
        long srcTotal = 0;
        for (Map<String, Object> r : src) {
            long n = whole(r.get("bookings"));
            bySource.merge(String.valueOf(r.get("source")), n, Long::sum);
            srcTotal += n;
        }
        long online = bySource.get("marketplace") + bySource.get("widget") + bySource.get("link");
        m.put("onlineShare", srcTotal > 0 ? round1(online * 100.0 / srcTotal) : 0.0);
        List<Map<String, Object>> sources = new ArrayList<>();
        bySource.forEach((k, v) -> sources.add(Map.of("source", k, "bookings", v)));
        m.put("sources", sources);

        // Clients seen, and how many had been here before (looked up LOOKBACK_DAYS back).
        Map<String, Object> cl = jdbc.queryForMap(
                "WITH inp AS (SELECT DISTINCT " + CLIENT_KEY + " AS ck FROM salon_appointments a "
                        + "  WHERE a.business_id = ? AND a.appointment_date BETWEEN ? AND ? AND a.status <> 'CANCELLED'), "
                        + "before AS (SELECT DISTINCT " + CLIENT_KEY + " AS ck FROM salon_appointments a "
                        + "  WHERE a.business_id = ? AND a.appointment_date BETWEEN ? AND ? AND a.status <> 'CANCELLED') "
                        + "SELECT COUNT(*) AS total, COUNT(*) FILTER (WHERE ck IN (SELECT ck FROM before WHERE ck IS NOT NULL)) AS returning "
                        + "FROM inp WHERE ck IS NOT NULL",
                businessId, start, end, businessId, start.minusDays(LOOKBACK_DAYS), start.minusDays(1));
        long clients = whole(cl.get("total"));
        long returning = whole(cl.get("returning"));
        m.put("clients", clients);
        m.put("returningClients", returning);
        m.put("newClients", Math.max(0, clients - returning));

        // Rebooking: of the visits completed in the period, the share whose client booked their
        // next visit within REBOOK_WINDOW_DAYS of it.
        Map<String, Object> rb = jdbc.queryForMap(
                "WITH k AS (SELECT a.id, a.appointment_date, a.created_at, a.status, " + CLIENT_KEY + " AS ck, "
                        + "  (" + VisitCounting.ONCE_A + ") AS once FROM salon_appointments a "
                        + "  WHERE a.business_id = ? AND a.appointment_date BETWEEN ? AND ? AND a.status <> 'CANCELLED') "
                        + "SELECT COUNT(*) AS done, COUNT(*) FILTER (WHERE EXISTS (SELECT 1 FROM k n WHERE n.ck = v.ck "
                        + "  AND n.appointment_date > v.appointment_date AND n.created_at IS NOT NULL "
                        + "  AND n.created_at::date BETWEEN v.appointment_date AND v.appointment_date + " + REBOOK_WINDOW_DAYS + ")) AS rebooked "
                        + "FROM k v WHERE v.status = 'COMPLETED' AND v.once AND v.ck IS NOT NULL AND v.appointment_date BETWEEN ? AND ?",
                businessId, start, end.plusDays(REBOOK_HORIZON_DAYS), start, end);
        long done = whole(rb.get("done"));
        m.put("rebookingRate", done > 0 ? round1(whole(rb.get("rebooked")) * 100.0 / done) : 0.0);

        // Occupancy: booked minutes over the minutes each active team member's weekly hours
        // give in the period (time off and one-off shifts are not subtracted yet).
        List<Map<String, Object>> staff = jdbc.queryForList(
                "WITH d AS (SELECT g::date AS day, UPPER(TRIM(TO_CHAR(g, 'FMDay'))) AS dow "
                        + "  FROM generate_series(?::date, ?::date, INTERVAL '1 day') g), "
                        + "avail AS (SELECT h.staff_id, SUM(EXTRACT(EPOCH FROM (h.end_time - h.start_time)) / 60) AS minutes "
                        + "  FROM d JOIN staff_working_hours h ON h.day_of_week = d.dow AND COALESCE(h.is_working, true) "
                        + "  JOIN staff st ON st.id = h.staff_id AND st.business_id = ? GROUP BY h.staff_id), "
                        + "booked AS (SELECT a.staff_id, SUM(EXTRACT(EPOCH FROM (a.end_time - a.start_time)) / 60) AS minutes, "
                        + "  COUNT(*) FILTER (WHERE " + VisitCounting.ONCE_A + ") AS visits, "
                        + "  COALESCE(SUM(a.price), 0) AS revenue "
                        + "  FROM salon_appointments a WHERE a.business_id = ? AND a.appointment_date BETWEEN ? AND ? "
                        + "  AND a.status <> 'CANCELLED' AND a.staff_id > 0 GROUP BY a.staff_id) "
                        + "SELECT st.name, COALESCE(av.minutes, 0) AS available, COALESCE(bk.minutes, 0) AS booked, "
                        + "  COALESCE(bk.visits, 0) AS visits, COALESCE(bk.revenue, 0) AS revenue "
                        + "FROM staff st LEFT JOIN avail av ON av.staff_id = st.id LEFT JOIN booked bk ON bk.staff_id = st.id "
                        + "WHERE st.business_id = ? AND (COALESCE(st.is_active, true) OR bk.minutes IS NOT NULL) "
                        + "ORDER BY COALESCE(bk.revenue, 0) DESC, st.name",
                start, end, businessId, businessId, start, end, businessId);
        double availAll = 0, bookedAll = 0;
        List<Map<String, Object>> staffOut = new ArrayList<>();
        for (Map<String, Object> r : staff) {
            double av = num(r.get("available"));
            double bk = num(r.get("booked"));
            availAll += av;
            bookedAll += Math.min(bk, av > 0 ? av : bk);
            Map<String, Object> s = new LinkedHashMap<>();
            s.put("name", r.get("name"));
            s.put("visits", whole(r.get("visits")));
            s.put("revenue", round2(num(r.get("revenue"))));
            s.put("bookedMinutes", Math.round(bk));
            s.put("availableMinutes", Math.round(av));
            s.put("utilization", av > 0 ? round1(Math.min(100.0, bk * 100.0 / av)) : null);
            staffOut.add(s);
        }
        m.put("utilization", availAll > 0 ? round1(Math.min(100.0, bookedAll * 100.0 / availAll)) : 0.0);
        m.put("staff", staffOut);
        return m;
    }

    // ── charts ──────────────────────────────────────────────────────────────

    /** Revenue per day for the period, with the previous period's same day number beside it. */
    List<Map<String, Object>> revenueTrend(int businessId, LocalDate start, LocalDate end, LocalDate prevStart, LocalDate prevEnd) {
        Map<LocalDate, Double> byDay = new HashMap<>();
        for (Map<String, Object> r : jdbc.queryForList(
                "SELECT s.sale_date::date AS day, COALESCE(SUM(s.total - COALESCE(s.tip_amount, 0)), 0) AS revenue "
                        + "FROM salon_sales s WHERE s.business_id = ? AND s.sale_date BETWEEN ? AND ? AND s.status = 'COMPLETED' "
                        + "GROUP BY 1",
                businessId, prevStart, end)) {
            Object d = r.get("day");
            LocalDate day = d instanceof java.sql.Date sd ? sd.toLocalDate() : LocalDate.parse(String.valueOf(d).substring(0, 10));
            byDay.put(day, num(r.get("revenue")));
        }
        List<Map<String, Object>> out = new ArrayList<>();
        long days = ChronoUnit.DAYS.between(start, end) + 1;
        for (int i = 0; i < days; i++) {
            LocalDate d = start.plusDays(i);
            LocalDate p = prevStart.plusDays(i);
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("date", d.toString());
            r.put("revenue", round2(byDay.getOrDefault(d, 0.0)));
            r.put("previous", p.isAfter(prevEnd) ? null : round2(byDay.getOrDefault(p, 0.0)));
            out.add(r);
        }
        return out;
    }

    List<Map<String, Object>> topServices(int businessId, LocalDate start, LocalDate end) {
        return jdbc.queryForList(
                "SELECT COALESCE(a.service_name, 'Unknown') AS name, COUNT(*) AS bookings, COALESCE(SUM(a.price), 0) AS revenue "
                        + "FROM salon_appointments a WHERE a.business_id = ? AND a.appointment_date BETWEEN ? AND ? "
                        + "AND a.status <> 'CANCELLED' AND a.service_id > 0 "
                        + "GROUP BY COALESCE(a.service_name, 'Unknown') ORDER BY revenue DESC, bookings DESC LIMIT 8",
                businessId, start, end);
    }

    /** Visits by ISO weekday (1 = Monday) and start hour. */
    List<Map<String, Object>> heatmap(int businessId, LocalDate start, LocalDate end) {
        return jdbc.queryForList(
                "SELECT EXTRACT(ISODOW FROM a.appointment_date)::int AS dow, EXTRACT(HOUR FROM a.start_time)::int AS hour, "
                        + "COUNT(*) AS bookings FROM salon_appointments a WHERE a.business_id = ? "
                        + "AND a.appointment_date BETWEEN ? AND ? AND a.status <> 'CANCELLED' AND " + VisitCounting.ONCE_A + " "
                        + "GROUP BY 1, 2 ORDER BY 1, 2",
                businessId, start, end);
    }

    /**
     * Monthly cohorts: clients whose first visit (within {@link #LOOKBACK_DAYS}) fell in each of
     * the last {@link #COHORT_MONTHS} months up to {@code end}, and the share who came back in
     * each following month.
     */
    List<Map<String, Object>> cohorts(int businessId, LocalDate end) {
        LocalDate firstMonth = end.withDayOfMonth(1).minusMonths(COHORT_MONTHS - 1);
        List<Map<String, Object>> rows = jdbc.queryForList(
                "WITH v AS (SELECT " + CLIENT_KEY + " AS ck, a.appointment_date AS day FROM salon_appointments a "
                        + "  WHERE a.business_id = ? AND a.appointment_date BETWEEN ? AND ? AND a.status <> 'CANCELLED' "
                        + "  AND a.appointment_date <= CURRENT_DATE), "
                        + "f AS (SELECT ck, date_trunc('month', MIN(day))::date AS cohort FROM v WHERE ck IS NOT NULL GROUP BY ck), "
                        + "m AS (SELECT DISTINCT v.ck, date_trunc('month', v.day)::date AS month FROM v WHERE v.ck IS NOT NULL) "
                        + "SELECT f.cohort, ((EXTRACT(YEAR FROM m.month) - EXTRACT(YEAR FROM f.cohort)) * 12 "
                        + "  + EXTRACT(MONTH FROM m.month) - EXTRACT(MONTH FROM f.cohort))::int AS k, COUNT(*) AS clients "
                        + "FROM f JOIN m ON m.ck = f.ck WHERE f.cohort >= ? AND m.month >= f.cohort GROUP BY 1, 2 ORDER BY 1, 2",
                businessId, firstMonth.minusDays(LOOKBACK_DAYS), end, firstMonth);
        Map<String, long[]> byCohort = new LinkedHashMap<>();
        for (int i = 0; i < COHORT_MONTHS; i++) byCohort.put(firstMonth.plusMonths(i).toString().substring(0, 7), new long[COHORT_MONTHS]);
        for (Map<String, Object> r : rows) {
            String c = String.valueOf(r.get("cohort")).substring(0, 7);
            int k = (int) whole(r.get("k"));
            long[] arr = byCohort.get(c);
            if (arr != null && k >= 0 && k < COHORT_MONTHS) arr[k] = whole(r.get("clients"));
        }
        List<Map<String, Object>> out = new ArrayList<>();
        int idx = 0;
        for (Map.Entry<String, long[]> e : byCohort.entrySet()) {
            long size = e.getValue()[0];
            List<Double> retained = new ArrayList<>();
            // Only months that have happened: the newest cohort has no "month 3" yet.
            for (int k = 1; k < COHORT_MONTHS - idx; k++) retained.add(size > 0 ? round1(e.getValue()[k] * 100.0 / size) : 0.0);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("month", e.getKey());
            row.put("clients", size);
            row.put("retained", retained);
            out.add(row);
            idx++;
        }
        return out;
    }

    // ── helpers ─────────────────────────────────────────────────────────────

    private static double num(Object v) {
        if (v == null) return 0;
        if (v instanceof Number n) return n.doubleValue();
        try {
            return Double.parseDouble(v.toString());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static long whole(Object v) {
        return Math.round(num(v));
    }

    private static double round1(double v) {
        return BigDecimal.valueOf(v).setScale(1, RoundingMode.HALF_UP).doubleValue();
    }

    private static double round2(double v) {
        return BigDecimal.valueOf(v).setScale(2, RoundingMode.HALF_UP).doubleValue();
    }
}
