package com.booksy.platform.analytics.v2;

import static com.booksy.platform.analytics.v2.V2Support.dbl;
import static com.booksy.platform.analytics.v2.V2Support.map;
import static com.booksy.platform.analytics.v2.V2Support.num;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Service;

/** SALONS & STAFF page: active/quiet salons, approval time, coverage, services, staff, district x category matrix, utilisation. */
@Service
public class SalonsService {

    private static final String[] DOW = {"MONDAY", "TUESDAY", "WEDNESDAY", "THURSDAY", "FRIDAY", "SATURDAY", "SUNDAY"};
    private static final String ONLINE_NOT_CANCELLED = "a.booking_source IN " + AnalyticsDefinitions.ONLINE_SOURCES + " AND a.status <> 'CANCELLED'";

    private final V2Support s;

    public SalonsService(V2Support support) {
        this.s = support;
    }

    // ----- shared state queries (also used by executive + snapshot) -----

    /**
     * Capacity CTEs for a date range: scheduled minutes (weekly working hours of active staff, minus approved full-day time off)
     * and booked minutes (PENDING/CONFIRMED/COMPLETED appointments, clipped per staff-day to the scheduled minutes) per staff.
     * Needs 4 date arguments: from, to (days), from, to (bookings). Breaks, partial time off and parallel services are not modelled.
     */
    static String capacityCte() {
        return "days AS (SELECT g::date AS d, (ARRAY['" + String.join("','", DOW) + "'])[EXTRACT(ISODOW FROM g)::int] AS dn FROM generate_series(?::date, ?::date, interval '1 day') g), "
                + "sd AS (SELECT st.id AS staff_id, st.business_id, days.d, SUM(EXTRACT(EPOCH FROM (h.end_time - h.start_time)) / 60.0) AS mins "
                + "FROM staff st JOIN staff_working_hours h ON h.staff_id = st.id AND h.is_working AND h.end_time > h.start_time JOIN days ON days.dn = h.day_of_week "
                + "WHERE st.is_active AND NOT EXISTS (SELECT 1 FROM time_off t WHERE t.staff_id = st.id AND t.is_full_day AND COALESCE(t.is_approved, TRUE) AND days.d BETWEEN t.start_date AND t.end_date) "
                + "GROUP BY st.id, st.business_id, days.d), "
                + "bk AS (SELECT a.staff_id, a.appointment_date AS d, SUM(EXTRACT(EPOCH FROM (a.end_time - a.start_time)) / 60.0) AS m FROM appointments a "
                + "WHERE a.status IN ('PENDING', 'CONFIRMED', 'COMPLETED') AND a.appointment_date BETWEEN ?::date AND ?::date AND a.staff_id IS NOT NULL GROUP BY 1, 2), "
                + "cap AS (SELECT sd.staff_id, sd.business_id, SUM(sd.mins) AS sched, SUM(LEAST(COALESCE(bk.m, 0), sd.mins)) AS booked FROM sd LEFT JOIN bk ON bk.staff_id = sd.staff_id AND bk.d = sd.d "
                + "GROUP BY sd.staff_id, sd.business_id)";
    }

    /** Counts of live salons with at least MIN_FREE_MINUTES free in the next days (today included); counted among live salons. */
    long liveWithFree(boolean includeTest, int days) {
        LocalDate today = V2Window.today();
        java.sql.Date a = V2Support.sqlDate(today);
        java.sql.Date b = V2Support.sqlDate(today.plusDays(days - 1L));
        Long n = s.jdbc.queryForObject("WITH " + capacityCte() + ", fb AS (SELECT business_id, SUM(sched - booked) AS free FROM cap GROUP BY business_id) "
                + "SELECT COUNT(*) FROM businesses b JOIN fb ON fb.business_id = b.id WHERE " + AnalyticsDefinitions.liveSalon(includeTest) + " AND fb.free >= " + AnalyticsDefinitions.MIN_FREE_MINUTES,
                Long.class, a, b, a, b);
        return n == null ? 0 : n;
    }

    long liveCount(boolean includeTest) {
        Long n = s.jdbc.queryForObject("SELECT COUNT(*) FROM businesses b WHERE " + AnalyticsDefinitions.liveSalon(includeTest), Long.class);
        return n == null ? 0 : n;
    }

    long bookableCount(boolean includeTest) {
        return liveWithFree(includeTest, AnalyticsDefinitions.BOOKABLE_DAYS);
    }

    /** Salons by state: LIVE, APPROVED_NOT_LIVE, PENDING, REJECTED, SUSPENDED (real salons unless includeTest). */
    Map<String, Long> salonsByState(boolean includeTest) {
        Map<String, Long> out = new LinkedHashMap<>();
        for (String k : new String[] {"LIVE", "APPROVED_NOT_LIVE", "PENDING", "REJECTED", "SUSPENDED"}) out.put(k, 0L);
        s.jdbc.query("SELECT CASE WHEN b.suspended_at IS NOT NULL THEN 'SUSPENDED' WHEN b.approval_status = 'PENDING' THEN 'PENDING' WHEN b.approval_status = 'REJECTED' THEN 'REJECTED' "
                + "WHEN b.approval_status = 'APPROVED' AND (" + AnalyticsDefinitions.liveSalon(true).replace("b.approval_status = 'APPROVED' AND b.suspended_at IS NULL AND ", "") + ") THEN 'LIVE' "
                + "WHEN b.approval_status = 'APPROVED' THEN 'APPROVED_NOT_LIVE' ELSE 'OTHER' END AS st, COUNT(*) AS c FROM businesses b WHERE TRUE"
                + (includeTest ? "" : " AND NOT COALESCE(b.is_test, FALSE)") + " GROUP BY 1", rs -> {
                    out.merge(rs.getString("st"), rs.getLong("c"), Long::sum);
                });
        return out;
    }

    // ----- active salons -----

    public Map<String, Object> active(V2Window w) {
        return s.respond("s.active", w, AnalyticsDefinitions.ACTIVE_SALON + " | " + AnalyticsDefinitions.LIVE_SALON + " | " + AnalyticsDefinitions.BOOKABLE_SALON
                + " Liquidity 48h = share of live salons with at least " + AnalyticsDefinitions.MIN_FREE_MINUTES + " free minutes in the next 2 days. "
                + "The series counts CURRENTLY live salons only (the live state has no history; see /executive/trend for snapshots).", x -> {
            boolean it = x.includeTest();
            long live = liveCount(it);
            long bookable = bookableCount(it);
            long free48 = liveWithFree(it, AnalyticsDefinitions.LIQUIDITY_DAYS);
            Long approved = s.jdbc.queryForObject("SELECT COUNT(*) FROM businesses b WHERE " + AnalyticsDefinitions.approvedSalon(it), Long.class);
            java.sql.Timestamp t0 = V2Window.utc(x.from().minusDays(29));
            java.sql.Timestamp t1 = x.end();
            Map<LocalDate, long[]> daily = new LinkedHashMap<>();
            s.jdbc.query("WITH bk AS (SELECT a.business_id AS bid, " + AnalyticsDefinitions.createdDay("a") + " AS d FROM appointments a JOIN businesses b ON b.id = a.business_id WHERE "
                    + AnalyticsDefinitions.liveSalon(it) + " AND " + ONLINE_NOT_CANCELLED + " AND a.created_at >= ? AND a.created_at < ?) "
                    + "SELECT g::date, (SELECT COUNT(DISTINCT bid) FROM bk WHERE d BETWEEN g::date - 6 AND g::date), (SELECT COUNT(DISTINCT bid) FROM bk WHERE d BETWEEN g::date - 29 AND g::date) "
                    + "FROM generate_series(?::date, ?::date, interval '1 day') g", rs -> {
                        daily.put(rs.getDate(1).toLocalDate(), new long[] {rs.getLong(2), rs.getLong(3)});
                    }, t0, t1, V2Support.sqlDate(x.from()), V2Support.sqlDate(x.to()));
            List<Map<String, Object>> series = new ArrayList<>();
            for (LocalDate t : x.buckets()) {
                LocalDate at = x.week() ? (t.plusDays(6).isAfter(x.to()) ? x.to() : t.plusDays(6)) : t;
                long[] v = daily.getOrDefault(at, new long[2]);
                series.add(map("t", t.toString(), "active7", v[0], "active30", v[1]));
            }
            long[] last = daily.getOrDefault(x.to(), new long[2]);
            return map("now", map("approved", approved == null ? 0 : approved, "live", live, "bookable", bookable, "withFree48h", free48, "withFree48hShare", V2Math.rate(free48, live)),
                    "series", series, "activeShare", V2Math.rate(last[1], live));
        });
    }

    // ----- quiet salons -----

    public Map<String, Object> quiet(V2Window w, int days) {
        int d = Math.max(1, Math.min(days, 365));
        return s.respond("s.quiet." + d, w, "Quiet salons: live salons with no online booking (not cancelled) created in the last " + d + " days; 'never' = no online booking at all. Oldest first, at most 100.", x -> {
            List<Map<String, Object>> items = s.jdbc.query("SELECT b.public_id::text AS sid, b.name AS name, NULLIF(trim(b.district), '') AS district, lb.last_at AS last_at "
                    + "FROM businesses b LEFT JOIN LATERAL (SELECT MAX(a.created_at) AS last_at FROM appointments a WHERE a.business_id = b.id AND " + ONLINE_NOT_CANCELLED + ") lb ON TRUE "
                    + "WHERE " + AnalyticsDefinitions.liveSalon(x.includeTest()) + " AND (lb.last_at IS NULL OR lb.last_at < NOW() - make_interval(days => ?)) "
                    + "ORDER BY lb.last_at NULLS FIRST, b.name LIMIT 100", (rs, i) -> {
                        java.sql.Timestamp ts = rs.getTimestamp("last_at");
                        Long since = ts == null ? null : (System.currentTimeMillis() - ts.getTime()) / 86_400_000L;
                        return map("salonId", rs.getString("sid"), "name", rs.getString("name"), "district", rs.getString("district"),
                                "lastOnlineBookingAt", ts == null ? null : ts.toInstant().toString(), "daysSince", since);
                    }, d);
            return map("days", d, "items", items, "count", items.size());
        });
    }

    // ----- approval time -----

    private static final String[] APPR_KEYS = {"h24", "d1_3", "d3_7", "d7plus"};
    private static final String[] APPR_LABELS = {"24 saatdan az", "1-3 gün", "3-7 gün", "7+ gün"};

    public Map<String, Object> approvalTime(V2Window w) {
        return s.respond("s.approval", w, "Approval time: hours from the salon being created to its approval, for salons approved in the window (real salons). Pending = salons waiting for approval now.", x -> {
            List<Double> hours = new ArrayList<>();
            long[] counts = new long[4];
            s.jdbc.query("SELECT EXTRACT(EPOCH FROM (b.approved_at - b.created_at)) / 3600.0 AS h FROM businesses b WHERE b.approval_status = 'APPROVED' AND b.approved_at >= ? AND b.approved_at < ?"
                    + (x.includeTest() ? "" : " AND NOT COALESCE(b.is_test, FALSE)"), rs -> {
                        double h = Math.max(0, rs.getDouble("h"));
                        hours.add(h);
                        counts[h < 24 ? 0 : h < 72 ? 1 : h < 168 ? 2 : 3]++;
                    }, x.start(), x.end());
            Double med = V2Math.median(hours);
            Double p90 = V2Math.percentile(hours, 0.9);
            Map<String, Object> pend = s.jdbc.queryForMap("SELECT COUNT(*) AS c, MIN(b.created_at) AS oldest FROM businesses b WHERE b.approval_status = 'PENDING'"
                    + (x.includeTest() ? "" : " AND NOT COALESCE(b.is_test, FALSE)"));
            java.sql.Timestamp oldest = (java.sql.Timestamp) pend.get("oldest");
            Double oldestH = oldest == null ? null : V2Math.round1((System.currentTimeMillis() - oldest.getTime()) / 3_600_000.0);
            return map("n", (long) hours.size(), "medianHours", med == null ? null : V2Math.round1(med), "p90Hours", p90 == null ? null : V2Math.round1(p90),
                    "buckets", V2Math.histogram(APPR_KEYS, APPR_LABELS, counts), "pending", map("count", num(pend.get("c")), "oldestHours", oldestH));
        });
    }

    // ----- coverage (photo / profile) -----

    public Map<String, Object> coverage(V2Window w) {
        return s.respond("s.coverage", w, "Profile coverage over approved, not suspended, real salons (as of now): logo, cover, description, address, coordinates, 1+ and 6+ photos, 5+ active visible services, "
                + "working hours, every active visible team member has working hours.", x -> {
            String ph = "(SELECT COUNT(*) FROM business_photos p WHERE p.business_id = b.id)";
            String sv = "(SELECT COUNT(*) FROM services s WHERE s.business_id = b.id AND s.is_active AND COALESCE(s.is_visible, TRUE))";
            String st = "(SELECT COUNT(*) FROM staff t WHERE t.business_id = b.id AND t.is_active AND t.visible)";
            String stH = "(SELECT COUNT(*) FROM staff t WHERE t.business_id = b.id AND t.is_active AND t.visible AND EXISTS (SELECT 1 FROM staff_working_hours h WHERE h.staff_id = t.id AND h.is_working))";
            Map<String, Object> r = s.jdbc.queryForMap("SELECT COUNT(*) AS n, COUNT(*) FILTER (WHERE COALESCE(trim(b.logo_url), '') <> '') AS logo, "
                    + "COUNT(*) FILTER (WHERE COALESCE(trim(b.cover_image_url), '') <> '') AS cover, COUNT(*) FILTER (WHERE COALESCE(trim(b.description), '') <> '') AS descr, "
                    + "COUNT(*) FILTER (WHERE COALESCE(trim(b.address), '') <> '') AS addr, COUNT(*) FILTER (WHERE b.latitude IS NOT NULL AND b.longitude IS NOT NULL) AS coords, "
                    + "COUNT(*) FILTER (WHERE " + ph + " >= 1) AS p1, COUNT(*) FILTER (WHERE " + ph + " >= 6) AS p6, COUNT(*) FILTER (WHERE " + sv + " >= 5) AS s5, "
                    + "COUNT(*) FILTER (WHERE EXISTS (SELECT 1 FROM business_hours h WHERE h.business_id = b.id AND h.is_enabled)) AS hrs, "
                    + "COUNT(*) FILTER (WHERE " + st + " > 0 AND " + st + " = " + stH + ") AS sth FROM businesses b WHERE " + AnalyticsDefinitions.approvedSalon(x.includeTest()));
            long n = num(r.get("n"));
            String[][] keys = {{"logo", "Loqo", "logo"}, {"cover", "Üz qabığı", "cover"}, {"description", "Təsvir", "descr"}, {"address", "Ünvan", "addr"}, {"coords", "Koordinat", "coords"},
                    {"photos1", "1+ foto", "p1"}, {"photos6", "6+ foto", "p6"}, {"services5", "5+ xidmət", "s5"}, {"hours", "İş saatı", "hrs"}, {"staffWithHours", "Bütün ustaların iş saatı", "sth"}};
            List<Map<String, Object>> items = new ArrayList<>();
            for (String[] k : keys) items.add(map("key", k[0], "label", k[1], "rate", V2Math.rate(num(r.get(k[2])), n)));
            return map("salons", n, "items", items);
        });
    }

    // ----- services and prices -----

    private static final double[] PRICE_BOUNDS = {10, 20, 30, 50, 80, 120};
    private static final String[] PRICE_KEYS = {"lt10", "10_20", "20_30", "30_50", "50_80", "80_120", "120plus"};
    private static final String[] PRICE_LABELS = {"<10", "10-20", "20-30", "30-50", "50-80", "80-120", "120+"};
    private static final String[] SPS_KEYS = {"0", "1_4", "5_9", "10_19", "20plus"};
    private static final String[] SPS_LABELS = {"0", "1-4", "5-9", "10-19", "20+"};

    public Map<String, Object> services(V2Window w) {
        return s.respond("s.services", w, "Active visible services of approved, real salons (as of now), prices in AZN. Median/quartiles per salon first category; services with price 0 are left out. "
                + "Histogram bins are in AZN. Services per salon counts active visible services.", x -> {
            String salons = AnalyticsDefinitions.approvedSalon(x.includeTest());
            List<Map<String, Object>> byCat = s.jdbc.query("SELECT bc.slug AS slug, COALESCE(bc.name_az, bc.name) AS name, COUNT(*) AS n, percentile_cont(0.5) WITHIN GROUP (ORDER BY sv.price) AS med, "
                    + "percentile_cont(0.25) WITHIN GROUP (ORDER BY sv.price) AS q1, percentile_cont(0.75) WITHIN GROUP (ORDER BY sv.price) AS q3 "
                    + "FROM services sv JOIN businesses b ON b.id = sv.business_id JOIN LATERAL (SELECT l.category_slug FROM business_category_links l WHERE l.business_id = b.id ORDER BY l.position LIMIT 1) fc ON TRUE "
                    + "JOIN business_categories bc ON bc.slug = fc.category_slug WHERE " + salons + " AND sv.is_active AND COALESCE(sv.is_visible, TRUE) AND sv.price > 0 "
                    + "GROUP BY bc.slug, bc.name_az, bc.name ORDER BY med DESC, name", (rs, i) -> map("slug", rs.getString("slug"), "name", rs.getString("name"), "median", V2Math.round2(rs.getDouble("med")),
                            "p25", V2Math.round2(rs.getDouble("q1")), "p75", V2Math.round2(rs.getDouble("q3")), "n", rs.getLong("n")));
            long[] hist = new long[PRICE_KEYS.length];
            s.jdbc.query("SELECT sv.price AS price FROM services sv JOIN businesses b ON b.id = sv.business_id WHERE " + salons + " AND sv.is_active AND COALESCE(sv.is_visible, TRUE) AND sv.price > 0",
                    rs -> {
                        hist[V2Math.bucketIndex(rs.getDouble("price"), PRICE_BOUNDS)]++;
                    });
            List<Double> per = new ArrayList<>();
            long[] pc = new long[SPS_KEYS.length];
            s.jdbc.query("SELECT (SELECT COUNT(*) FROM services sv WHERE sv.business_id = b.id AND sv.is_active AND COALESCE(sv.is_visible, TRUE)) AS c FROM businesses b WHERE " + salons, rs -> {
                long c = rs.getLong("c");
                per.add((double) c);
                pc[c == 0 ? 0 : c < 5 ? 1 : c < 10 ? 2 : c < 20 ? 3 : 4]++;
            });
            Double med = V2Math.median(per);
            return map("priceByCategory", byCat, "priceHistogram", V2Math.histogram(PRICE_KEYS, PRICE_LABELS, hist),
                    "servicesPerSalon", map("buckets", V2Math.histogram(SPS_KEYS, SPS_LABELS, pc), "median", med, "salons", (long) per.size()));
        });
    }

    // ----- staff -----

    private static final String[] STAFF_KEYS = {"0", "1", "2", "3", "4_5", "6plus"};
    private static final String[] STAFF_LABELS = {"0", "1", "2", "3", "4-5", "6+"};

    public Map<String, Object> staff(V2Window w) {
        return s.respond("s.staff", w, "Team size of approved, real salons (as of now): active staff per salon. Hours coverage = active staff with at least one working day / active staff. Accounts = staff linked to a login (staff.user_id).", x -> {
            List<Double> per = new ArrayList<>();
            long[] pc = new long[STAFF_KEYS.length];
            s.jdbc.query("SELECT (SELECT COUNT(*) FROM staff t WHERE t.business_id = b.id AND t.is_active) AS c FROM businesses b WHERE " + AnalyticsDefinitions.approvedSalon(x.includeTest()), rs -> {
                long c = rs.getLong("c");
                per.add((double) c);
                pc[c == 0 ? 0 : c == 1 ? 1 : c == 2 ? 2 : c == 3 ? 3 : c <= 5 ? 4 : 5]++;
            });
            Map<String, Object> r = s.jdbc.queryForMap("SELECT COUNT(*) AS total, COUNT(*) FILTER (WHERE EXISTS (SELECT 1 FROM staff_working_hours h WHERE h.staff_id = t.id AND h.is_working)) AS with_hours, "
                    + "COUNT(*) FILTER (WHERE t.user_id IS NOT NULL) AS with_account FROM staff t JOIN businesses b ON b.id = t.business_id WHERE t.is_active AND "
                    + AnalyticsDefinitions.approvedSalon(x.includeTest()));
            Double med = V2Math.median(per);
            return map("staffPerSalon", map("buckets", V2Math.histogram(STAFF_KEYS, STAFF_LABELS, pc), "median", med, "salons", (long) per.size()),
                    "hoursCoverage", V2Math.rate(num(r.get("with_hours")), num(r.get("total"))),
                    "accounts", map("total", num(r.get("total")), "withAccount", num(r.get("with_account"))));
        });
    }

    // ----- district x category matrix -----

    public Map<String, Object> coverageMatrix(V2Window w) {
        return s.respond("s.matrix", w, "Supply coverage: live salons by district and first category (as of now). District 'Naməlum' = not filled in. " + AnalyticsDefinitions.LIVE_SALON, x -> {
            boolean it = x.includeTest();
            List<Map<String, Object>> cells = s.jdbc.query("SELECT COALESCE(NULLIF(trim(b.district), ''), 'Naməlum') AS district, fc.category_slug AS slug, COUNT(*) AS c FROM businesses b "
                    + "JOIN LATERAL (SELECT l.category_slug FROM business_category_links l WHERE l.business_id = b.id ORDER BY l.position LIMIT 1) fc ON TRUE WHERE " + AnalyticsDefinitions.liveSalon(it)
                    + " GROUP BY 1, 2 ORDER BY 1, 2", (rs, i) -> map("district", rs.getString("district"), "category", rs.getString("slug"), "live", rs.getLong("c")));
            List<Map<String, Object>> districts = s.jdbc.query("SELECT COALESCE(NULLIF(trim(b.district), ''), 'Naməlum') AS district, COUNT(*) FILTER (WHERE " + AnalyticsDefinitions.liveSalon(it).replace("b.approval_status = 'APPROVED' AND b.suspended_at IS NULL AND ", "")
                    + ") AS live, COUNT(*) AS approved FROM businesses b WHERE " + AnalyticsDefinitions.approvedSalon(it) + " GROUP BY 1 ORDER BY live DESC, approved DESC, 1",
                    (rs, i) -> map("district", rs.getString("district"), "live", rs.getLong("live"), "approved", rs.getLong("approved")));
            List<Map<String, Object>> cats = s.jdbc.query("SELECT bc.slug AS slug, COALESCE(bc.name_az, bc.name) AS name, (SELECT COUNT(*) FROM businesses b JOIN LATERAL (SELECT l.category_slug FROM business_category_links l "
                    + "WHERE l.business_id = b.id ORDER BY l.position LIMIT 1) fc ON TRUE WHERE fc.category_slug = bc.slug AND " + AnalyticsDefinitions.liveSalon(it) + ") AS live "
                    + "FROM business_categories bc WHERE bc.active ORDER BY bc.sort_order, name", (rs, i) -> map("slug", rs.getString("slug"), "name", rs.getString("name"), "live", rs.getLong("live")));
            long unknown = 0;
            for (Map<String, Object> d : districts) if ("Naməlum".equals(d.get("district"))) unknown = num(d.get("live"));
            return map("districts", districts, "categories", cats, "cells", cells, "unknownDistrict", unknown);
        });
    }

    // ----- utilisation -----

    public Map<String, Object> utilisation(V2Window w, String level, int limit, String order) {
        boolean staffLevel = "staff".equalsIgnoreCase(level);
        if (!staffLevel && level != null && !level.isBlank() && !"salon".equalsIgnoreCase(level)) throw new IllegalArgumentException("level salon və ya staff olmalıdır");
        int lim = Math.max(1, Math.min(limit, 100));
        boolean asc = "asc".equalsIgnoreCase(order);
        String approx = "Approximation: scheduled minutes = weekly working hours of active staff on each day of the window minus approved full-day time off; booked minutes = PENDING/CONFIRMED/COMPLETED "
                + "appointments of that staff (online or salon-entered), clipped per staff-day to the scheduled minutes. Breaks, partial time off, parallel services and appointments outside working hours are not modelled. "
                + "Fill = booked / scheduled; empty = scheduled - booked.";
        return s.respond("s.util." + (staffLevel ? "staff" : "salon") + "." + lim + "." + asc, w, approx, x -> {
            java.sql.Date a = V2Support.sqlDate(x.from());
            java.sql.Date b = V2Support.sqlDate(x.to());
            String real = AnalyticsDefinitions.approvedSalon(x.includeTest());
            Map<String, Object> plat = s.jdbc.queryForMap("WITH " + capacityCte() + " SELECT COALESCE(SUM(cap.sched), 0) AS sched, COALESCE(SUM(cap.booked), 0) AS booked "
                    + "FROM cap JOIN businesses b ON b.id = cap.business_id WHERE " + real, a, b, a, b);
            double ps = dbl(plat.get("sched"));
            double pb = dbl(plat.get("booked"));
            String sql = staffLevel
                    ? "WITH " + capacityCte() + " SELECT b.public_id::text AS sid, b.name AS name, st.public_id::text AS stid, st.name AS stname, cap.sched AS sched, cap.booked AS booked FROM cap "
                            + "JOIN businesses b ON b.id = cap.business_id JOIN staff st ON st.id = cap.staff_id WHERE " + real + " AND cap.sched > 0 "
                    : "WITH " + capacityCte() + " SELECT b.public_id::text AS sid, b.name AS name, NULL::text AS stid, NULL::text AS stname, SUM(cap.sched) AS sched, SUM(cap.booked) AS booked FROM cap "
                            + "JOIN businesses b ON b.id = cap.business_id WHERE " + real + " GROUP BY b.id, b.public_id, b.name HAVING SUM(cap.sched) > 0 ";
            sql = "SELECT * FROM (" + sql + ") q ORDER BY (q.booked / NULLIF(q.sched, 0)) " + (asc ? "ASC" : "DESC") + " NULLS LAST, q.name LIMIT " + lim;
            List<Map<String, Object>> items = s.jdbc.query(sql, (rs, i) -> {
                double sc = rs.getDouble("sched");
                double bk = rs.getDouble("booked");
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("salonId", rs.getString("sid"));
                m.put("name", rs.getString("name"));
                if (staffLevel) {
                    m.put("staffId", rs.getString("stid"));
                    m.put("staffName", rs.getString("stname"));
                }
                m.put("bookedMinutes", Math.round(bk));
                m.put("scheduledMinutes", Math.round(sc));
                m.put("fillPct", V2Math.fillPct(bk, sc));
                m.put("emptyMinutes", V2Math.emptyMinutes(bk, sc));
                return m;
            }, a, b, a, b);
            return map("approximation", approx, "platform", map("bookedMinutes", Math.round(pb), "scheduledMinutes", Math.round(ps), "fillPct", V2Math.fillPct(pb, ps),
                    "emptyMinutes", V2Math.emptyMinutes(pb, ps)), "items", items, "n", (long) items.size());
        });
    }
}
