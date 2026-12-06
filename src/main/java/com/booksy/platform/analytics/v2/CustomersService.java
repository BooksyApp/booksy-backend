package com.booksy.platform.analytics.v2;

import static com.booksy.platform.analytics.v2.V2Support.map;
import static com.booksy.platform.analytics.v2.V2Support.num;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Service;

/** CUSTOMERS page: activity (DAU/WAU/MAU), activation, cohorts, gaps, segments, registration wall, LTV, demand by district. */
@Service
public class CustomersService {

    private final V2Support s;

    public CustomersService(V2Support support) {
        this.s = support;
    }

    private static String onlineBookings(boolean includeTest) {
        return "FROM appointments a JOIN businesses b ON b.id = a.business_id WHERE " + AnalyticsDefinitions.realBooking(includeTest)
                + " AND a.booking_source IN " + AnalyticsDefinitions.ONLINE_SOURCES + " AND COALESCE(a.client_email, '') <> ''";
    }

    // ----- active customers -----

    /** Distinct (e-mail, Baku day) of customer transactions: booking created, booking cancelled by the customer, review written. */
    static String activityCte(boolean includeTest) {
        String e = "lower(a.client_email)";
        return "act AS (SELECT DISTINCT e, d FROM ("
                + "SELECT " + e + " AS e, " + AnalyticsDefinitions.createdDay("a") + " AS d " + onlineBookings(includeTest) + " AND a.created_at >= ? AND a.created_at < ? "
                + "UNION ALL SELECT " + e + ", ((a.cancelled_at AT TIME ZONE 'UTC') AT TIME ZONE 'Asia/Baku')::date " + onlineBookings(includeTest)
                + " AND a.cancelled_by = 'CUSTOMER' AND a.cancelled_at >= ? AND a.cancelled_at < ? "
                + "UNION ALL SELECT lower(u.email), ((r.created_at AT TIME ZONE 'UTC') AT TIME ZONE 'Asia/Baku')::date FROM reviews r JOIN users u ON u.id = r.user_id "
                + "JOIN businesses b ON b.id = r.business_id WHERE " + AnalyticsDefinitions.customerUser(includeTest) + (includeTest ? "" : " AND NOT COALESCE(b.is_test, FALSE)")
                + " AND r.created_at >= ? AND r.created_at < ?) x WHERE e IS NOT NULL)";
    }

    private Object activeData(V2Window w) {
        LocalDate lo = w.from().minusDays(29);
        java.sql.Timestamp t0 = V2Window.utc(lo);
        java.sql.Timestamp t1 = w.end();
        Map<LocalDate, long[]> daily = new LinkedHashMap<>();
        s.jdbc.query("WITH " + activityCte(w.includeTest()) + " SELECT g::date AS t, (SELECT COUNT(DISTINCT e) FROM act WHERE d = g::date), "
                + "(SELECT COUNT(DISTINCT e) FROM act WHERE d BETWEEN g::date - 6 AND g::date), (SELECT COUNT(DISTINCT e) FROM act WHERE d BETWEEN g::date - 29 AND g::date) "
                + "FROM generate_series(?::date, ?::date, interval '1 day') g ORDER BY 1", rs -> {
                    daily.put(rs.getDate(1).toLocalDate(), new long[] {rs.getLong(2), rs.getLong(3), rs.getLong(4)});
                }, t0, t1, t0, t1, t0, t1, V2Support.sqlDate(w.from()), V2Support.sqlDate(w.to()));
        // bookers per bucket: distinct e-mails creating an online booking; new = their first ever booking falls in the same bucket
        Map<LocalDate, long[]> bookers = new LinkedHashMap<>();
        s.jdbc.query("WITH bk AS (SELECT lower(a.client_email) AS e, " + AnalyticsDefinitions.createdDay("a") + " AS d " + onlineBookings(w.includeTest()) + "), "
                + "fb AS (SELECT e, MIN(d) AS first_d FROM bk GROUP BY e) SELECT " + w.bucketSql("bk.d") + " AS t, COUNT(DISTINCT bk.e), "
                + "COUNT(DISTINCT bk.e) FILTER (WHERE " + w.bucketSql("fb.first_d") + " = " + w.bucketSql("bk.d") + ") FROM bk JOIN fb ON fb.e = bk.e "
                + "WHERE bk.d BETWEEN ? AND ? GROUP BY 1", rs -> {
                    bookers.put(rs.getDate(1).toLocalDate(), new long[] {rs.getLong(2), rs.getLong(3)});
                }, V2Support.sqlDate(w.from()), V2Support.sqlDate(w.to()));
        List<Map<String, Object>> series = new ArrayList<>();
        for (LocalDate t : w.buckets()) {
            // a week point shows the values on its last day inside the window
            LocalDate at = w.week() ? (t.plusDays(6).isAfter(w.to()) ? w.to() : t.plusDays(6)) : t;
            long[] d = daily.getOrDefault(at, new long[3]);
            long[] bk = bookers.getOrDefault(t, new long[2]);
            series.add(map("t", t.toString(), "dau", d[0], "wau", d[1], "mau", d[2], "bookers", bk[0], "newBookers", bk[1], "returningBookers", bk[0] - bk[1]));
        }
        long[] last = daily.getOrDefault(w.to(), new long[3]);
        // usage: logged-in web customers (funnel events carry user_id); the mobile app sends nothing yet
        Map<LocalDate, long[]> usage = new LinkedHashMap<>();
        String origin = w.includeTest() ? "" : " AND origin IS DISTINCT FROM 'TEST'";
        s.jdbc.query("WITH ev AS (SELECT DISTINCT user_id, ((created_at AT TIME ZONE 'UTC') AT TIME ZONE 'Asia/Baku')::date AS d FROM funnel_events "
                + "WHERE app IN ('web_customer', 'ios_customer', 'android_customer') AND user_id IS NOT NULL AND created_at >= ? AND created_at < ?" + origin + ") "
                + "SELECT g::date, (SELECT COUNT(*) FROM ev WHERE d = g::date), (SELECT COUNT(DISTINCT user_id) FROM ev WHERE d BETWEEN g::date - 6 AND g::date), "
                + "(SELECT COUNT(DISTINCT user_id) FROM ev WHERE d BETWEEN g::date - 29 AND g::date) FROM generate_series(?::date, ?::date, interval '1 day') g", rs -> {
                    usage.put(rs.getDate(1).toLocalDate(), new long[] {rs.getLong(2), rs.getLong(3), rs.getLong(4)});
                }, t0, t1, V2Support.sqlDate(w.from()), V2Support.sqlDate(w.to()));
        List<Map<String, Object>> useSeries = new ArrayList<>();
        for (LocalDate t : w.buckets()) {
            LocalDate at = w.week() ? (t.plusDays(6).isAfter(w.to()) ? w.to() : t.plusDays(6)) : t;
            long[] d = usage.getOrDefault(at, new long[3]);
            useSeries.add(map("t", t.toString(), "dau", d[0], "wau", d[1], "mau", d[2]));
        }
        long[] ul = usage.getOrDefault(w.to(), new long[3]);
        return map("series", series, "latest", map("dau", last[0], "wau", last[1], "mau", last[2]),
                "usage", map("series", useSeries, "latest", map("dau", ul[0], "wau", ul[1], "mau", ul[2]), "scope", "customer website and customer app, logged-in users"));
    }

    public Map<String, Object> active(V2Window w) {
        return s.respond("c.active", w, AnalyticsDefinitions.ACTIVE_CUSTOMER + " bookers = distinct customers who created an online booking in the bucket; new = their first ever online booking is in the bucket. "
                + "usage = distinct logged-in user_id seen on the customer website or the customer mobile app (only app versions that send the beacon are seen).", this::activeData);
    }

    // ----- activation -----

    private Object activationData(V2Window x) {
        V2Window w = x.alignedToWeeks();
        String sql = "WITH u AS (SELECT u.id, lower(u.email) AS e, u.created_at, "
                + "(SELECT MIN(a.created_at) FROM appointments a JOIN businesses b ON b.id = a.business_id WHERE lower(a.client_email) = lower(u.email) AND a.created_at >= u.created_at "
                + "AND a.booking_source IN " + AnalyticsDefinitions.ONLINE_SOURCES + " AND " + AnalyticsDefinitions.realBooking(w.includeTest()) + ") AS first_b "
                + "FROM users u WHERE " + AnalyticsDefinitions.customerUser(w.includeTest()) + " AND u.created_at >= ? AND u.created_at < ?) "
                + "SELECT date_trunc('week', ((created_at AT TIME ZONE 'UTC') AT TIME ZONE 'Asia/Baku'))::date AS wk, COUNT(*) AS signups, "
                + "COUNT(*) FILTER (WHERE created_at <= NOW() - interval '7 days') AS m7, "
                + "COUNT(*) FILTER (WHERE created_at <= NOW() - interval '7 days' AND first_b <= created_at + interval '7 days') AS b7, "
                + "COUNT(*) FILTER (WHERE created_at <= NOW() - interval '30 days') AS m30, "
                + "COUNT(*) FILTER (WHERE created_at <= NOW() - interval '30 days' AND first_b <= created_at + interval '30 days') AS b30, "
                + "COUNT(*) FILTER (WHERE first_b IS NOT NULL) AS bookers FROM u GROUP BY 1 ORDER BY 1";
        Map<LocalDate, Map<String, Object>> rows = new LinkedHashMap<>();
        s.jdbc.query(sql, rs -> {
            rows.put(rs.getDate("wk").toLocalDate(), map("signups", rs.getLong("signups"), "m7", rs.getLong("m7"), "b7", rs.getLong("b7"),
                    "m30", rs.getLong("m30"), "b30", rs.getLong("b30")));
        }, w.start(), w.end());
        List<Map<String, Object>> cohorts = new ArrayList<>();
        long sg = 0;
        long m7 = 0;
        long b7 = 0;
        long m30 = 0;
        long b30 = 0;
        for (LocalDate t : w.buckets()) {
            Map<String, Object> r = rows.get(t);
            long signups = r == null ? 0 : num(r.get("signups"));
            long cm7 = r == null ? 0 : num(r.get("m7"));
            long cb7 = r == null ? 0 : num(r.get("b7"));
            long cm30 = r == null ? 0 : num(r.get("m30"));
            long cb30 = r == null ? 0 : num(r.get("b30"));
            sg += signups;
            m7 += cm7;
            b7 += cb7;
            m30 += cm30;
            b30 += cb30;
            cohorts.add(map("t", t.toString(), "signups", signups, "booked7d", V2Math.rate(cb7, cm7), "booked30d", V2Math.rate(cb30, cm30),
                    "mature7d", signups > 0 && cm7 == signups, "mature30d", signups > 0 && cm30 == signups));
        }
        List<Double> gaps = new ArrayList<>();
        s.jdbc.query("SELECT EXTRACT(EPOCH FROM (first_b - created_at)) / 86400.0 AS days FROM (SELECT u.created_at, (SELECT MIN(a.created_at) FROM appointments a JOIN businesses b ON b.id = a.business_id "
                + "WHERE lower(a.client_email) = lower(u.email) AND a.created_at >= u.created_at AND a.booking_source IN " + AnalyticsDefinitions.ONLINE_SOURCES
                + " AND " + AnalyticsDefinitions.realBooking(w.includeTest()) + ") AS first_b FROM users u WHERE " + AnalyticsDefinitions.customerUser(w.includeTest())
                + " AND u.created_at >= ? AND u.created_at < ?) z WHERE first_b IS NOT NULL", rs -> {
                    gaps.add(Math.max(0, rs.getDouble("days")));
                }, w.start(), w.end());
        Double med = V2Math.median(gaps);
        return map("cohorts", cohorts, "overall", map("signups", sg, "booked7d", V2Math.rate(b7, m7), "booked30d", V2Math.rate(b30, m30)),
                "medianDaysToFirstBooking", med == null ? null : V2Math.round1(med), "n", (long) gaps.size());
    }

    public Map<String, Object> activation(V2Window w) {
        return s.respond("c.activation", w.alignedToWeeks(), "Activation: share of new customer accounts (signup week cohorts) that created their first online booking within 7 / 30 days of signing up. "
                + "Only signups older than 7 / 30 days are in the denominator (n), younger ones are not mature yet. Median = days from signup to first booking (customers who booked).", this::activationData);
    }

    // ----- cohorts (retention) -----

    public Map<String, Object> cohorts(V2Window x, String basis) {
        String b = basis == null || basis.isBlank() ? "firstBooking" : basis;
        if (!b.equals("firstBooking") && !b.equals("signup")) throw new IllegalArgumentException("basis firstBooking və ya signup olmalıdır");
        V2Window w = x.alignedToWeeks();
        return s.respond("c.cohorts." + b, w, AnalyticsDefinitions.RETENTION + " (basis=" + b + ")", y -> {
            LocalDate today = V2Window.today();
            String wk = "date_trunc('week', " + AnalyticsDefinitions.createdLocal("a") + ")::date";
            String cohort = b.equals("signup")
                    ? "SELECT lower(u.email) AS e, date_trunc('week', ((u.created_at AT TIME ZONE 'UTC') AT TIME ZONE 'Asia/Baku'))::date AS w FROM users u WHERE " + AnalyticsDefinitions.customerUser(y.includeTest())
                    : "SELECT e, MIN(w) AS w FROM bw GROUP BY e";
            String sql = "WITH bw AS (SELECT DISTINCT lower(a.client_email) AS e, " + wk + " AS w " + onlineBookings(y.includeTest()) + "), c AS (" + cohort + ") "
                    + "SELECT c.w, COUNT(*) AS size, COUNT(*) FILTER (WHERE EXISTS (SELECT 1 FROM bw x WHERE x.e = c.e AND x.w = c.w + 7)) AS r1, "
                    + "COUNT(*) FILTER (WHERE EXISTS (SELECT 1 FROM bw x WHERE x.e = c.e AND x.w = c.w + 28)) AS r4, "
                    + "COUNT(*) FILTER (WHERE EXISTS (SELECT 1 FROM bw x WHERE x.e = c.e AND x.w = c.w + 56)) AS r8, "
                    + "COUNT(*) FILTER (WHERE EXISTS (SELECT 1 FROM bw x WHERE x.e = c.e AND x.w = c.w + 84)) AS r12 "
                    + "FROM c WHERE c.w BETWEEN ? AND ? GROUP BY c.w ORDER BY c.w";
            Map<LocalDate, long[]> rows = new LinkedHashMap<>();
            s.jdbc.query(sql, rs -> {
                rows.put(rs.getDate("w").toLocalDate(), new long[] {rs.getLong("size"), rs.getLong("r1"), rs.getLong("r4"), rs.getLong("r8"), rs.getLong("r12")});
            }, V2Support.sqlDate(y.from()), V2Support.sqlDate(y.to()));
            List<Map<String, Object>> out = new ArrayList<>();
            int[] ks = {1, 4, 8, 12};
            for (LocalDate t : y.buckets()) {
                long[] r = rows.getOrDefault(t, new long[5]);
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("t", t.toString());
                m.put("size", r[0]);
                for (int i = 0; i < ks.length; i++) m.put("w" + ks[i], V2Math.cohortCell(r[i + 1], r[0], V2Math.weekMature(t, ks[i], today)));
                out.add(m);
            }
            return map("basis", b, "cohorts", out);
        });
    }

    // ----- gaps between bookings and bookings per customer -----

    private static final String[] GAP_KEYS = {"d0_7", "d8_14", "d15_30", "d31_60", "d61_90", "d90plus"};
    private static final String[] GAP_LABELS = {"0-7 gün", "8-14 gün", "15-30 gün", "31-60 gün", "61-90 gün", "90+ gün"};
    private static final String[] PER_KEYS = {"1", "2", "3", "4plus"};
    private static final String[] PER_LABELS = {"1", "2", "3", "4+"};

    public Map<String, Object> gaps(V2Window w) {
        return s.respond("c.gaps", w, "Gap between bookings: days between two consecutive visit dates of the same customer (online bookings, not cancelled, one per visit day), counted when the later visit is in the window. "
                + "Median is replaced by the values themselves when fewer than 5. Per customer: online bookings (visits) of customers who booked in the window.", x -> {
            String vcte = "v AS (SELECT lower(a.client_email) AS e, a.appointment_date AS d FROM appointments a JOIN businesses b ON b.id = a.business_id WHERE "
                    + AnalyticsDefinitions.realBooking(x.includeTest()) + " AND a.booking_source IN " + AnalyticsDefinitions.ONLINE_SOURCES
                    + " AND COALESCE(a.client_email, '') <> '' AND a.status <> 'CANCELLED' GROUP BY 1, 2)";
            String visits = "WITH " + vcte + ", g AS (SELECT e, d, d - LAG(d) OVER (PARTITION BY e ORDER BY d) AS gap FROM v) ";
            long[] counts = new long[GAP_KEYS.length];
            List<Double> gaps = new ArrayList<>();
            s.jdbc.query(visits + "SELECT gap FROM g WHERE gap IS NOT NULL AND d BETWEEN ? AND ?", rs -> {
                int d = rs.getInt("gap");
                counts[d <= 7 ? 0 : d <= 14 ? 1 : d <= 30 ? 2 : d <= 60 ? 3 : d <= 90 ? 4 : 5]++;
                gaps.add((double) d);
            }, V2Support.sqlDate(x.from()), V2Support.sqlDate(x.to()));
            Double med = V2Math.median(gaps);
            Map<String, Object> gapData = new LinkedHashMap<>();
            gapData.put("buckets", V2Math.histogram(GAP_KEYS, GAP_LABELS, counts));
            gapData.put("n", (long) gaps.size());
            gapData.put("medianDays", gaps.size() < 5 ? null : med == null ? null : V2Math.round1(med));
            if (gaps.size() < 5) gapData.put("values", gaps);
            long[] per = new long[PER_KEYS.length];
            long[] n = new long[1];
            s.jdbc.query("WITH " + vcte + " "
                    + "SELECT COUNT(*) AS c FROM v WHERE d BETWEEN ? AND ? GROUP BY e", rs -> {
                        long c = rs.getLong("c");
                        per[c >= 4 ? 3 : (int) c - 1]++;
                        n[0]++;
                    }, V2Support.sqlDate(x.from()), V2Support.sqlDate(x.to()));
            return map("gapDays", gapData, "perCustomer", map("buckets", V2Math.histogram(PER_KEYS, PER_LABELS, per), "n", n[0]));
        });
    }

    // ----- segments -----

    public Map<String, Object> segments(V2Window w) {
        return s.respond("c.segments", w, "Customer segments as of today (window ignored). Lifecycle: neverBooked = account without any online booking, oneTime = 1 visit, repeat = 2+ visits (non-cancelled online visits, one per visit day). "
                + "RFM among customers with a visit, first match wins: new = first visit within 30 days; vip = 4+ visits and last visit within 60 days; active = last visit within 60 days; atRisk = 61-90 days; lost = more than 90 days. "
                + "churn90 = lost / customers with a visit.", x -> {
            String sql = "WITH v AS (SELECT lower(a.client_email) AS e, a.appointment_date AS d FROM appointments a JOIN businesses b ON b.id = a.business_id WHERE "
                    + AnalyticsDefinitions.realBooking(x.includeTest()) + " AND a.booking_source IN " + AnalyticsDefinitions.ONLINE_SOURCES
                    + " AND COALESCE(a.client_email, '') <> '' AND a.status <> 'CANCELLED' AND a.appointment_date <= (NOW() AT TIME ZONE 'Asia/Baku')::date GROUP BY 1, 2), "
                    + "p AS (SELECT e, COUNT(*) AS n, MIN(d) AS first_d, MAX(d) AS last_d FROM v GROUP BY e), "
                    + "c AS (SELECT COALESCE(p.n, 0) AS n, p.first_d, p.last_d FROM users u LEFT JOIN p ON p.e = lower(u.email) WHERE " + AnalyticsDefinitions.customerUser(x.includeTest()) + "), "
                    + "t AS (SELECT (NOW() AT TIME ZONE 'Asia/Baku')::date AS today) "
                    + "SELECT COUNT(*) AS customers, COUNT(*) FILTER (WHERE n = 0) AS never, COUNT(*) FILTER (WHERE n = 1) AS one, COUNT(*) FILTER (WHERE n >= 2) AS rep, "
                    + "COUNT(*) FILTER (WHERE n >= 1 AND first_d >= t.today - 30) AS r_new, "
                    + "COUNT(*) FILTER (WHERE n >= 1 AND first_d < t.today - 30 AND n >= 4 AND last_d >= t.today - 60) AS r_vip, "
                    + "COUNT(*) FILTER (WHERE n >= 1 AND first_d < t.today - 30 AND NOT (n >= 4 AND last_d >= t.today - 60) AND last_d >= t.today - 60) AS r_active, "
                    + "COUNT(*) FILTER (WHERE n >= 1 AND first_d < t.today - 30 AND last_d < t.today - 60 AND last_d >= t.today - 90) AS r_risk, "
                    + "COUNT(*) FILTER (WHERE n >= 1 AND first_d < t.today - 30 AND last_d < t.today - 90) AS r_lost, "
                    + "COUNT(*) FILTER (WHERE n >= 1) AS bookers FROM c, t";
            Map<String, Object> r = s.jdbc.queryForMap(sql);
            long customers = num(r.get("customers"));
            long bookers = num(r.get("bookers"));
            List<Map<String, Object>> life = List.of(
                    map("key", "neverBooked", "count", num(r.get("never")), "pct", V2Math.pct(num(r.get("never")), customers)),
                    map("key", "oneTime", "count", num(r.get("one")), "pct", V2Math.pct(num(r.get("one")), customers)),
                    map("key", "repeat", "count", num(r.get("rep")), "pct", V2Math.pct(num(r.get("rep")), customers)));
            String[][] rfm = {{"new", "r_new"}, {"vip", "r_vip"}, {"active", "r_active"}, {"atRisk", "r_risk"}, {"lost", "r_lost"}};
            List<Map<String, Object>> rf = new ArrayList<>();
            for (String[] k : rfm) rf.add(map("key", k[0], "count", num(r.get(k[1])), "pct", V2Math.pct(num(r.get(k[1])), bookers)));
            return map("base", map("customers", customers, "bookers", bookers), "lifecycle", life, "rfm", rf, "churn90", V2Math.rate(num(r.get("r_lost")), bookers));
        });
    }

    // ----- registration wall -----

    public Map<String, Object> registrationWall(V2Window w) {
        return s.respond("c.wall", w, "Registration wall (customer website, distinct anon_id, real traffic): started = anon sent signup_started in the window; done = anon sent signup_done; "
                + "lost = started with no later signup_done. Checkout: anon sent checkout_started and neither signup_done nor booking_created followed within 1 hour (checkouts of the last hour are not counted yet).", x -> {
            String origin = x.includeTest() ? "" : " AND origin IS DISTINCT FROM 'TEST'";
            String ev = "FROM funnel_events WHERE app = 'web_customer' AND created_at >= ? AND created_at < ?" + origin;
            Map<String, Object> r = s.jdbc.queryForMap("SELECT COUNT(DISTINCT anon_id) FILTER (WHERE event = 'signup_started') AS started, COUNT(DISTINCT anon_id) FILTER (WHERE event = 'signup_done') AS done, "
                    + "COUNT(DISTINCT anon_id) FILTER (WHERE event = 'signup_started' AND NOT EXISTS (SELECT 1 FROM funnel_events d WHERE d.anon_id = funnel_events.anon_id AND d.event = 'signup_done' "
                    + "AND d.created_at >= funnel_events.created_at)) AS lost " + ev, x.start(), x.end());
            long started = num(r.get("started"));
            long lost = num(r.get("lost"));
            Map<LocalDate, long[]> byT = new LinkedHashMap<>();
            s.jdbc.query("SELECT " + x.bucketSql("((created_at AT TIME ZONE 'UTC') AT TIME ZONE 'Asia/Baku')") + " AS t, COUNT(DISTINCT anon_id) FILTER (WHERE event = 'signup_started'), "
                    + "COUNT(DISTINCT anon_id) FILTER (WHERE event = 'signup_done'), COUNT(DISTINCT anon_id) FILTER (WHERE event = 'signup_started' AND NOT EXISTS (SELECT 1 FROM funnel_events d "
                    + "WHERE d.anon_id = funnel_events.anon_id AND d.event = 'signup_done' AND d.created_at >= funnel_events.created_at)) " + ev + " GROUP BY 1", rs -> {
                        byT.put(rs.getDate(1).toLocalDate(), new long[] {rs.getLong(2), rs.getLong(3), rs.getLong(4)});
                    }, x.start(), x.end());
            List<Map<String, Object>> series = new ArrayList<>();
            for (LocalDate t : x.buckets()) {
                long[] v = byT.getOrDefault(t, new long[3]);
                series.add(map("t", t.toString(), "started", v[0], "done", v[1], "lossPct", V2Math.pct(v[2], v[0]), "n", v[0]));
            }
            Map<String, Object> ck = s.jdbc.queryForMap("SELECT COUNT(DISTINCT anon_id) AS n, COUNT(DISTINCT anon_id) FILTER (WHERE EXISTS (SELECT 1 FROM funnel_events d WHERE d.anon_id = c.anon_id "
                    + "AND d.event IN ('signup_done', 'booking_created') AND d.created_at >= c.created_at AND d.created_at <= c.created_at + interval '1 hour')) AS ok "
                    + "FROM funnel_events c WHERE c.app = 'web_customer' AND c.event = 'checkout_started' AND c.created_at >= ? AND c.created_at < ? AND c.created_at <= NOW() - interval '1 hour'"
                    + origin.replace("origin", "c.origin"), x.start(), x.end());
            long ckN = num(ck.get("n"));
            long ckOk = num(ck.get("ok"));
            return map("signup", map("started", started, "done", num(r.get("done")), "lost", lost, "lossPct", V2Math.pct(lost, started), "n", started), "series", series,
                    "checkout", map("started", ckN, "convertedWithin1h", ckOk, "lossPct", V2Math.pct(ckN - ckOk, ckN), "n", ckN));
        });
    }

    // ----- LTV -----

    public Map<String, Object> ltv(V2Window x) {
        return s.respond("c.ltv", x, "Customer value to date (no extrapolation): customers = accounts created in the signup month; bookers = those with an online booking; GMV = price of their completed (probable) bookings; "
                + "commission = commission of settled sales tied to their bookings. Per-customer values are null while nobody in the cohort booked.", w -> {
            String sub = "SELECT u.created_at, (SELECT COUNT(*) FROM appointments a JOIN businesses b ON b.id = a.business_id WHERE lower(a.client_email) = lower(u.email) AND a.booking_source IN "
                    + AnalyticsDefinitions.ONLINE_SOURCES + " AND " + AnalyticsDefinitions.realBooking(w.includeTest()) + ") AS bk, "
                    + "(SELECT COALESCE(SUM(a.price), 0) FROM appointments a JOIN businesses b ON b.id = a.business_id WHERE lower(a.client_email) = lower(u.email) AND a.booking_source IN "
                    + AnalyticsDefinitions.ONLINE_SOURCES + " AND " + AnalyticsDefinitions.realBooking(w.includeTest()) + " AND " + AnalyticsDefinitions.COMPLETED_PROBABLE + ") AS gmv, "
                    + "(SELECT COALESCE(SUM(si.commission_amount), 0) FROM settlement_items si JOIN sales sl ON sl.id = si.sale_id JOIN appointments a ON a.id = sl.appointment_id "
                    + "WHERE lower(a.client_email) = lower(u.email)) AS comm FROM users u WHERE " + AnalyticsDefinitions.customerUser(w.includeTest()) + " AND u.created_at >= ? AND u.created_at < ?";
            Map<LocalDate, double[]> byM = new LinkedHashMap<>();
            s.jdbc.query("SELECT date_trunc('month', ((created_at AT TIME ZONE 'UTC') AT TIME ZONE 'Asia/Baku'))::date AS m, COUNT(*), COUNT(*) FILTER (WHERE bk > 0), SUM(gmv), SUM(comm) FROM ("
                    + sub + ") z GROUP BY 1 ORDER BY 1", rs -> {
                        byM.put(rs.getDate(1).toLocalDate(), new double[] {rs.getLong(2), rs.getLong(3), rs.getDouble(4), rs.getDouble(5)});
                    }, w.start(), w.end());
            List<Map<String, Object>> cohorts = new ArrayList<>();
            double tc = 0;
            double tb = 0;
            double tg = 0;
            double tm = 0;
            for (Map.Entry<LocalDate, double[]> e : byM.entrySet()) {
                double[] v = e.getValue();
                tc += v[0];
                tb += v[1];
                tg += v[2];
                tm += v[3];
                cohorts.add(map("t", e.getKey().toString(), "customers", (long) v[0], "bookers", (long) v[1],
                        "gmvPerCustomer", v[1] > 0 ? V2Math.ratio(v[2], (long) v[0]) : null, "commissionPerCustomer", v[1] > 0 ? V2Math.ratio(v[3], (long) v[0]) : null, "n", (long) v[0]));
            }
            Map<String, Object> overall = map("customers", (long) tc, "bookers", (long) tb, "gmv", V2Math.round2(tg), "commission", V2Math.round2(tm),
                    "gmvPerCustomer", tb > 0 ? V2Math.ratio(tg, (long) tc) : null, "gmvPerBooker", V2Math.ratio(tg, (long) tb), "commissionPerCustomer", tb > 0 ? V2Math.ratio(tm, (long) tc) : null,
                    "commissionPerBooker", V2Math.ratio(tm, (long) tb));
            return map("cohorts", cohorts, "overall", overall);
        });
    }

    // ----- demand by district -----

    public Map<String, Object> demandByDistrict(V2Window w) {
        return s.respond("c.district", w, AnalyticsDefinitions.ONLINE_BOOKING + " Demand geography: online bookings created in the window grouped by the salon's district ('Naməlum' when empty); customers = distinct e-mails.", x -> {
            List<Map<String, Object>> items = s.jdbc.query("SELECT COALESCE(NULLIF(trim(b.district), ''), 'Naməlum') AS district, COUNT(*) AS bookings, COUNT(DISTINCT lower(a.client_email)) AS customers "
                    + onlineBookings(x.includeTest()) + " AND a.created_at >= ? AND a.created_at < ? GROUP BY 1 ORDER BY bookings DESC, 1",
                    (rs, i) -> map("district", rs.getString("district"), "bookings", rs.getLong("bookings"), "customers", rs.getLong("customers")), x.start(), x.end());
            return map("items", items);
        });
    }
}
