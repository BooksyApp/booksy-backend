package com.booksy.platform.analytics.v2;

import static com.booksy.platform.analytics.v2.AnalyticsDefinitions.COMPLETED_PROBABLE;
import static com.booksy.platform.analytics.v2.AnalyticsDefinitions.PAST;
import static com.booksy.platform.analytics.v2.AnalyticsDefinitions.PAST_VISIT;
import static com.booksy.platform.analytics.v2.V2Support.dbl;
import static com.booksy.platform.analytics.v2.V2Support.map;
import static com.booksy.platform.analytics.v2.V2Support.num;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Service;

/**
 * BOOKINGS-CORE panels (BKG-01..BKG-30): status split, sources, GMV, cancellations, no-show, lead time, heatmap,
 * repeat, top services. Real bookings only unless includeTest; {@code scope=online} (default) = customer-made.
 */
@Service
public class BookingsCoreService {

    private static final String[] STATUSES = {"PENDING", "CONFIRMED", "COMPLETED", "CANCELLED", "NO_SHOW"};

    private final V2Support s;

    public BookingsCoreService(V2Support support) {
        this.s = support;
    }

    private static String from(V2Window w) {
        return "FROM appointments a JOIN businesses b ON b.id = a.business_id WHERE " + AnalyticsDefinitions.realBooking(w.includeTest())
                + " AND " + AnalyticsDefinitions.scope(w.onlineOnly());
    }

    private static final String VISIT_RANGE = " AND a.appointment_date BETWEEN ? AND ?";
    private static final String CREATED_RANGE = " AND a.created_at >= ? AND a.created_at < ?";

    // ----- summary -----

    private Object summaryData(V2Window w) {
        String base = from(w);
        Timestamp a = w.start();
        Timestamp b = w.end();
        Map<String, Object> out = new LinkedHashMap<>();
        long[] created = new long[2];
        s.jdbc.query("SELECT COUNT(*) AS c, COUNT(*) FILTER (WHERE a.status = 'CANCELLED') AS x " + base + CREATED_RANGE, rs -> {
            created[0] = rs.getLong("c");
            created[1] = rs.getLong("x");
        }, a, b);
        Map<String, Object> visit = s.jdbc.queryForMap("SELECT COUNT(*) FILTER (WHERE " + COMPLETED_PROBABLE + ") AS completed, "
                + "COALESCE(SUM(a.price) FILTER (WHERE " + COMPLETED_PROBABLE + "), 0) AS gmv, "
                + "AVG(a.price) FILTER (WHERE " + COMPLETED_PROBABLE + " AND a.price IS NOT NULL) AS avg_ticket, "
                + "COUNT(*) FILTER (WHERE " + PAST_VISIT + ") AS past, COUNT(*) FILTER (WHERE a.status = 'NO_SHOW' AND " + PAST + ") AS no_show "
                + base + VISIT_RANGE, V2Support.sqlDate(w.from()), V2Support.sqlDate(w.to()));
        out.put("created", created[0]);
        out.put("completed", num(visit.get("completed")));
        out.put("cancelled", created[1]);
        out.put("noShow", num(visit.get("no_show")));
        out.put("gmv", V2Math.round2(dbl(visit.get("gmv")) == null ? 0 : dbl(visit.get("gmv"))));
        Double avg = dbl(visit.get("avg_ticket"));
        out.put("avgTicket", avg == null ? null : V2Math.round2(avg));
        out.put("takeRate", takeRate(w));
        out.put("cancelRate", V2Math.rate(created[1], created[0]));
        out.put("noShowRate", V2Math.rate(num(visit.get("no_show")), num(visit.get("past"))));
        return out;
    }

    /** {v, commission, paidGmv, n}: commission / paid GMV of settlement items created in the window; null when no paid GMV. */
    Map<String, Object> takeRate(V2Window w) {
        Map<String, Object> r = s.jdbc.queryForMap("SELECT COALESCE(SUM(si.commission_amount), 0) AS commission, COALESCE(SUM(si.gross_amount), 0) AS gross, COUNT(*) AS n "
                + "FROM settlement_items si JOIN businesses b ON b.id = si.business_id "
                + "WHERE si.created_at >= ? AND si.created_at < ? AND si.gross_amount > 0" + (w.includeTest() ? "" : " AND NOT COALESCE(b.is_test, FALSE)"),
                w.start(), w.end());
        double gross = dbl(r.get("gross")) == null ? 0 : dbl(r.get("gross"));
        double comm = dbl(r.get("commission")) == null ? 0 : dbl(r.get("commission"));
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("v", gross > 0 ? Math.min(100.0, V2Math.round1(comm * 100.0 / gross)) : null);
        m.put("commission", V2Math.round2(comm));
        m.put("paidGmv", V2Math.round2(gross));
        m.put("n", num(r.get("n")));
        return m;
    }

    public Map<String, Object> summary(V2Window w) {
        return s.respond("b.summary", w, AnalyticsDefinitions.ONLINE_BOOKING + " | " + AnalyticsDefinitions.COMPLETED_BOOKING + " | " + AnalyticsDefinitions.GMV
                + " | " + AnalyticsDefinitions.TAKE_RATE + " | Cancel rate = cancelled / created in the window (status as of now). No-show rate = NO_SHOW / past visits that were completed, confirmed or no-show (visit date in the window).",
                this::summaryData);
    }

    // ----- status split -----

    public Map<String, Object> statusSplit(V2Window w) {
        return s.respond("b.status", w, AnalyticsDefinitions.ONLINE_BOOKING + " Bookings counted on the day they were created, by their status now.", x -> {
            String sql = "SELECT " + x.bucketSql(AnalyticsDefinitions.createdDay("a")) + " AS t, "
                    + "COUNT(*) FILTER (WHERE a.status = 'PENDING'), COUNT(*) FILTER (WHERE a.status = 'CONFIRMED'), "
                    + "COUNT(*) FILTER (WHERE a.status = 'COMPLETED'), COUNT(*) FILTER (WHERE a.status = 'CANCELLED'), "
                    + "COUNT(*) FILTER (WHERE a.status = 'NO_SHOW'), COUNT(*) " + from(x) + CREATED_RANGE + " GROUP BY 1";
            List<Map<String, Object>> series = s.countSeries(x, sql, new String[] {"PENDING", "CONFIRMED", "COMPLETED", "CANCELLED", "NO_SHOW", "total"},
                    x.start(), x.end());
            Map<String, Object> totals = new LinkedHashMap<>();
            for (String k : STATUSES) totals.put(k, 0L);
            totals.put("total", 0L);
            for (Map<String, Object> row : series) {
                for (String k : STATUSES) totals.merge(k, (Long) row.get(k), (p, q) -> (Long) p + (Long) q);
                totals.merge("total", (Long) row.get("total"), (p, q) -> (Long) p + (Long) q);
            }
            return map("series", series, "totals", totals);
        });
    }

    // ----- source split -----

    private static final Map<String, String> SOURCE_LABELS = Map.of(
            "web_marketplace", "Marketplace", "web_link", "Salonun linki", "qr", "QR", "widget", "Vidjet", "web", "Web (köhnə)",
            "app_ios", "iOS tətbiq", "app_android", "Android tətbiq", "hub", "Salon (hub)", "admin", "Admin", "api", "API");

    public Map<String, Object> sourceSplit(V2Window w) {
        return s.respond("b.source", w, AnalyticsDefinitions.ONLINE_BOOKING + " Shows every source (scope is ignored): online = customer-made, the rest salon-entered. Bookings created in the window.",
                x -> {
                    List<Map<String, Object>> rows = s.jdbc.queryForList("SELECT COALESCE(a.booking_source, 'unknown') AS src, COUNT(*) AS c "
                            + "FROM appointments a JOIN businesses b ON b.id = a.business_id WHERE " + AnalyticsDefinitions.realBooking(x.includeTest())
                            + CREATED_RANGE + " GROUP BY 1 ORDER BY c DESC, 1", x.start(), x.end());
                    long total = 0;
                    long online = 0;
                    for (Map<String, Object> r : rows) {
                        total += num(r.get("c"));
                        if (isOnline((String) r.get("src"))) online += num(r.get("c"));
                    }
                    List<Map<String, Object>> items = new ArrayList<>();
                    for (Map<String, Object> r : rows) {
                        String src = (String) r.get("src");
                        items.add(map("source", src, "label", SOURCE_LABELS.getOrDefault(src, src), "count", num(r.get("c")),
                                "sharePct", V2Math.pct(num(r.get("c")), total), "online", isOnline(src)));
                    }
                    return map("items", items, "total", total, "onlineShare", V2Math.rate(online, total), "salonEnteredShare", V2Math.rate(total - online, total));
                },
                List.of("BKG-26: tətbiq rezervləri app_ios/app_android olaraq yalnız yeni tətbiq versiyası booking_source göndərəndən sonra görünür; köhnə versiyaların rezervləri 'web' kimi qalır."));
    }

    static boolean isOnline(String src) {
        return src != null && switch (src) {
            case "web", "web_marketplace", "web_link", "qr", "widget", "app_ios", "app_android" -> true;
            default -> false;
        };
    }

    // ----- GMV -----

    public Map<String, Object> gmv(V2Window w) {
        return s.respond("b.gmv", w, AnalyticsDefinitions.GMV + " " + AnalyticsDefinitions.COMPLETED_BOOKING + " Expected GMV = price of CONFIRMED bookings from now on (scope applies).", x -> {
            Map<LocalDate, double[]> byT = new LinkedHashMap<>();
            s.jdbc.query("SELECT " + x.bucketSql("a.appointment_date") + " AS t, COALESCE(SUM(a.price), 0), COUNT(*), COUNT(a.price) " + from(x)
                    + " AND " + COMPLETED_PROBABLE + VISIT_RANGE + " GROUP BY 1", rs -> {
                        byT.put(rs.getDate(1).toLocalDate(), new double[] {rs.getDouble(2), rs.getLong(3), rs.getLong(4)});
                    }, V2Support.sqlDate(x.from()), V2Support.sqlDate(x.to()));
            List<Map<String, Object>> series = new ArrayList<>();
            double gmv = 0;
            long completed = 0;
            long priced = 0;
            for (LocalDate t : x.buckets()) {
                double[] v = byT.getOrDefault(t, new double[3]);
                gmv += v[0];
                completed += (long) v[1];
                priced += (long) v[2];
                series.add(map("t", t.toString(), "gmv", V2Math.round2(v[0]), "completed", (long) v[1], "avgTicket", V2Math.ratio(v[0], (long) v[2])));
            }
            BigDecimal expected = s.jdbc.queryForObject("SELECT COALESCE(SUM(a.price), 0) " + from(x)
                    + " AND a.status = 'CONFIRMED' AND NOT " + PAST, BigDecimal.class);
            Map<String, Object> total = map("gmv", V2Math.round2(gmv), "completed", completed, "avgTicket", V2Math.ratio(gmv, priced),
                    "expectedGmv", V2Math.round2(expected.doubleValue()), "takeRate", takeRate(x));
            return map("series", series, "total", total);
        });
    }

    // ----- cancellations -----

    public Map<String, Object> cancellations(V2Window w) {
        return s.respond("b.cancel", w, AnalyticsDefinitions.ONLINE_BOOKING + " Cancel rate = cancelled / created per day or week (status now). Who/reason: bookings cancelled in the window "
                + "(PLATFORM counts as SYSTEM; none recorded = UNKNOWN). Late = a customer cancellation made inside the salon's cancellation window before the visit.", x -> {
            List<Map<String, Object>> series = new ArrayList<>();
            Map<LocalDate, long[]> byT = new LinkedHashMap<>();
            s.jdbc.query("SELECT " + x.bucketSql(AnalyticsDefinitions.createdDay("a")) + " AS t, COUNT(*), COUNT(*) FILTER (WHERE a.status = 'CANCELLED') " + from(x)
                    + CREATED_RANGE + " GROUP BY 1", rs -> {
                        byT.put(rs.getDate(1).toLocalDate(), new long[] {rs.getLong(2), rs.getLong(3)});
                    }, x.start(), x.end());
            long created = 0;
            long cancelled = 0;
            for (LocalDate t : x.buckets()) {
                long[] v = byT.getOrDefault(t, new long[2]);
                created += v[0];
                cancelled += v[1];
                series.add(V2Math.rateRow(t, v[1], v[0]));
            }
            String cancelBase = from(x) + " AND a.status = 'CANCELLED' AND a.cancelled_at >= ? AND a.cancelled_at < ?";
            List<Map<String, Object>> who = new ArrayList<>();
            long cancelledNow = 0;
            List<Map<String, Object>> rows = s.jdbc.queryForList("SELECT CASE a.cancelled_by WHEN 'CUSTOMER' THEN 'CUSTOMER' WHEN 'SALON' THEN 'SALON' "
                    + "WHEN 'PLATFORM' THEN 'SYSTEM' ELSE 'UNKNOWN' END AS who, COUNT(*) AS c " + cancelBase + " GROUP BY 1 ORDER BY c DESC, 1", x.start(), x.end());
            for (Map<String, Object> r : rows) cancelledNow += num(r.get("c"));
            for (Map<String, Object> r : rows) who.add(map("who", r.get("who"), "count", num(r.get("c")), "pct", V2Math.pct(num(r.get("c")), cancelledNow)));
            List<Map<String, Object>> reasons = s.jdbc.query("SELECT COALESCE(NULLIF(UPPER(a.cancellation_reason), ''), 'NONE') AS reason, COUNT(*) AS c " + cancelBase
                    + " GROUP BY 1 ORDER BY c DESC, 1", (rs, i) -> map("reason", rs.getString("reason"), "count", rs.getLong("c")), x.start(), x.end());
            Map<String, Object> late = s.jdbc.queryForMap("SELECT COUNT(*) FILTER (WHERE a.cancelled_by = 'CUSTOMER') AS by_customer, "
                    + "COUNT(*) FILTER (WHERE a.cancelled_by = 'CUSTOMER' AND ((a.cancelled_at AT TIME ZONE 'UTC') AT TIME ZONE 'Asia/Baku') "
                    + "> ((a.appointment_date + a.start_time) - make_interval(hours => COALESCE(b.cancellation_window_hours, 0)))) AS late " + cancelBase, x.start(), x.end());
            return map("rate", V2Math.rate(cancelled, created), "series", series, "byWho", who, "byReason", reasons,
                    "late", V2Math.rate(num(late.get("late")), num(late.get("by_customer"))));
        });
    }

    // ----- no-show -----

    public Map<String, Object> noShow(V2Window w) {
        return s.respond("b.noshow", w, AnalyticsDefinitions.ONLINE_BOOKING + " No-show rate = NO_SHOW / past visits (completed, confirmed or no-show whose time has passed), by visit date. Late minutes are as noted by the salon.", x -> {
            Map<LocalDate, long[]> byT = new LinkedHashMap<>();
            s.jdbc.query("SELECT " + x.bucketSql("a.appointment_date") + " AS t, COUNT(*) FILTER (WHERE " + PAST_VISIT + "), COUNT(*) FILTER (WHERE a.status = 'NO_SHOW' AND " + PAST + ") "
                    + from(x) + VISIT_RANGE + " GROUP BY 1", rs -> {
                        byT.put(rs.getDate(1).toLocalDate(), new long[] {rs.getLong(2), rs.getLong(3)});
                    }, V2Support.sqlDate(x.from()), V2Support.sqlDate(x.to()));
            List<Map<String, Object>> series = new ArrayList<>();
            long past = 0;
            long ns = 0;
            for (LocalDate t : x.buckets()) {
                long[] v = byT.getOrDefault(t, new long[2]);
                past += v[0];
                ns += v[1];
                series.add(V2Math.rateRow(t, v[1], v[0]));
            }
            List<Map<String, Object>> bySalon = s.jdbc.query("SELECT b.public_id::text AS sid, b.name AS name, COUNT(*) FILTER (WHERE a.status = 'NO_SHOW' AND " + PAST + ") AS ns, "
                    + "COUNT(*) FILTER (WHERE " + PAST_VISIT + ") AS past " + from(x) + VISIT_RANGE
                    + " GROUP BY b.id, b.public_id, b.name HAVING COUNT(*) FILTER (WHERE a.status = 'NO_SHOW' AND " + PAST + ") > 0 ORDER BY ns DESC, name LIMIT 10",
                    (rs, i) -> map("salonId", rs.getString("sid"), "name", rs.getString("name"), "noShow", rs.getLong("ns"), "past", rs.getLong("past"),
                            "rate", V2Math.rate(rs.getLong("ns"), rs.getLong("past"))), V2Support.sqlDate(x.from()), V2Support.sqlDate(x.to()));
            Map<String, Object> late = s.jdbc.queryForMap("SELECT AVG(a.late_minutes) FILTER (WHERE a.late_minutes > 0) AS avg_late, COUNT(*) FILTER (WHERE a.late_minutes > 0) AS late_n "
                    + from(x) + VISIT_RANGE, V2Support.sqlDate(x.from()), V2Support.sqlDate(x.to()));
            Double avg = dbl(late.get("avg_late"));
            return map("rate", V2Math.rate(ns, past), "series", series, "bySalon", bySalon, "avgLateMinutes", avg == null ? null : V2Math.round1(avg),
                    "lateCount", num(late.get("late_n")));
        });
    }

    // ----- lead time -----

    private static final String[] LEAD_KEYS = {"sameDay", "nextDay", "d2_3", "d4_7", "d8_14", "d15plus"};
    private static final String[] LEAD_LABELS = {"Eyni gün", "Sabah", "2-3 gün", "4-7 gün", "8-14 gün", "15+ gün"};

    public Map<String, Object> leadTime(V2Window w) {
        return s.respond("b.lead", w, AnalyticsDefinitions.ONLINE_BOOKING + " Lead time = Baku days between the booking being made and the visit date (made after the visit date counts as same day). Bookings created in the window.", x -> {
            long[] counts = new long[LEAD_KEYS.length];
            List<Double> days = new ArrayList<>();
            s.jdbc.query("SELECT GREATEST(0, a.appointment_date - " + AnalyticsDefinitions.createdDay("a") + ") AS d " + from(x) + CREATED_RANGE, rs -> {
                int d = rs.getInt("d");
                int idx = d <= 0 ? 0 : d == 1 ? 1 : d <= 3 ? 2 : d <= 7 ? 3 : d <= 14 ? 4 : 5;
                counts[idx]++;
                days.add((double) d);
            }, x.start(), x.end());
            Double med = V2Math.median(days);
            return map("buckets", V2Math.histogram(LEAD_KEYS, LEAD_LABELS, counts), "n", (long) days.size(), "medianDays", med == null ? null : V2Math.round1(med));
        });
    }

    // ----- heatmap -----

    public Map<String, Object> heatmap(V2Window w) {
        return s.respond("b.heat", w, AnalyticsDefinitions.ONLINE_BOOKING + " visit = day of week (Mon=1) and start hour of non-cancelled visits with a visit date in the window; created = when the booking was made (Baku time), bookings created in the window.",
                x -> map("visit", cells(x, "EXTRACT(ISODOW FROM a.appointment_date)::int", "EXTRACT(HOUR FROM a.start_time)::int", from(x) + " AND a.status <> 'CANCELLED'" + VISIT_RANGE,
                        V2Support.sqlDate(x.from()), V2Support.sqlDate(x.to())),
                        "created", cells(x, "EXTRACT(ISODOW FROM " + AnalyticsDefinitions.createdLocal("a") + ")::int", "EXTRACT(HOUR FROM " + AnalyticsDefinitions.createdLocal("a") + ")::int",
                                from(x) + CREATED_RANGE, x.start(), x.end())));
    }

    private Map<String, Object> cells(V2Window x, String dowExpr, String hourExpr, String fromWhere, Object... args) {
        long[][] grid = new long[8][24];
        long[] n = new long[1];
        s.jdbc.query("SELECT " + dowExpr + " AS dow, " + hourExpr + " AS hr, COUNT(*) AS c " + fromWhere + " GROUP BY 1, 2", rs -> {
            int dow = rs.getInt("dow");
            int hr = rs.getInt("hr");
            if (dow >= 1 && dow <= 7 && hr >= 0 && hr < 24) {
                grid[dow][hr] = rs.getLong("c");
                n[0] += rs.getLong("c");
            }
        }, args);
        List<Map<String, Object>> cells = new ArrayList<>();
        for (int d = 1; d <= 7; d++) for (int h = 0; h < 24; h++) cells.add(map("dow", d, "hour", h, "v", grid[d][h]));
        return map("cells", cells, "n", n[0]);
    }

    // ----- repeat / rebook -----

    public Map<String, Object> repeat(V2Window w) {
        return s.respond("b.repeat", w, "Repeat k days: among customers (by e-mail) whose first online booking was created in the window and is at least k days old, the share whose second online booking "
                + "came within k days. Rebook 7d: of completed (probable) visits in the window that ended at least 7 days ago, the share followed by a new non-cancelled booking at the same salon by the same customer within 7 days of the visit.", x -> {
            Map<String, Object> out = new LinkedHashMap<>();
            String firsts = "WITH b AS (SELECT lower(a.client_email) AS e, a.created_at AS c, ROW_NUMBER() OVER (PARTITION BY lower(a.client_email) ORDER BY a.created_at, a.id) AS rn "
                    + from(x).replace("AND " + AnalyticsDefinitions.scope(x.onlineOnly()), "AND a.booking_source IN " + AnalyticsDefinitions.ONLINE_SOURCES)
                    + " AND a.status <> 'CANCELLED' AND COALESCE(a.client_email, '') <> ''), "
                    + "f AS (SELECT e, c FROM b WHERE rn = 1 AND c >= ? AND c < ?), s2 AS (SELECT e, c FROM b WHERE rn = 2) ";
            for (int k : new int[] {30, 60, 90}) {
                Map<String, Object> r = s.jdbc.queryForMap(firsts + "SELECT COUNT(*) AS n, COUNT(*) FILTER (WHERE s2.c <= f.c + make_interval(days => " + k + ")) AS num "
                        + "FROM f LEFT JOIN s2 ON s2.e = f.e WHERE f.c <= NOW() - make_interval(days => " + k + ")", x.start(), x.end());
                out.put("repeat" + k, V2Math.rate(num(r.get("num")), num(r.get("n"))));
            }
            Map<String, Object> rb = s.jdbc.queryForMap("SELECT COUNT(DISTINCT (a.business_id, lower(a.client_email), a.appointment_date)) AS n, "
                    + "COUNT(DISTINCT (a.business_id, lower(a.client_email), a.appointment_date)) FILTER (WHERE EXISTS (SELECT 1 FROM appointments a2 WHERE a2.business_id = a.business_id "
                    + "AND lower(a2.client_email) = lower(a.client_email) AND a2.id <> a.id AND a2.status <> 'CANCELLED' AND a2.appointment_date > a.appointment_date "
                    + "AND a2.appointment_date <= a.appointment_date + 7)) AS num " + from(x) + " AND " + COMPLETED_PROBABLE
                    + " AND COALESCE(a.client_email, '') <> '' AND a.appointment_date + 7 <= (NOW() AT TIME ZONE 'Asia/Baku')::date" + VISIT_RANGE,
                    V2Support.sqlDate(x.from()), V2Support.sqlDate(x.to()));
            out.put("rebook7d", V2Math.rate(num(rb.get("num")), num(rb.get("n"))));
            return out;
        });
    }

    // ----- reschedules (not recorded) -----

    public Map<String, Object> reschedules(V2Window w) {
        return s.respond("b.resched", w, "Reschedules: how often a booking's time is changed.", x -> null,
                List.of("ölçülmür: appointments cədvəlində vaxt dəyişmə sayğacı və ya hadisəsi yoxdur (BKG-30). Lazım olan: appointments.rescheduled_count və ya audit hadisəsi 'reschedule'."));
    }

    // ----- top services / categories -----

    public Map<String, Object> topServices(V2Window w) {
        return s.respond("b.topservices", w, AnalyticsDefinitions.ONLINE_BOOKING + " Top 15 services by bookings created in the window (service name lower-cased); GMV = price of non-cancelled bookings; categories = the salon's first category.", x -> {
            String base = from(x) + CREATED_RANGE + " AND a.status <> 'CANCELLED'";
            List<Map<String, Object>> services = s.jdbc.query("SELECT MIN(a.service_name) AS name, COUNT(*) AS c, COALESCE(SUM(a.price), 0) AS gmv " + base
                    + " AND COALESCE(a.service_name, '') <> '' GROUP BY lower(a.service_name) ORDER BY c DESC, name LIMIT 15",
                    (rs, i) -> map("name", rs.getString("name"), "count", rs.getLong("c"), "gmv", V2Math.round2(rs.getDouble("gmv"))), x.start(), x.end());
            List<Map<String, Object>> cats = s.jdbc.query("SELECT bc.slug AS slug, COALESCE(bc.name_az, bc.name) AS name, COUNT(*) AS c " + base.replace("WHERE", "JOIN LATERAL (SELECT l.category_slug FROM business_category_links l WHERE l.business_id = b.id ORDER BY l.position LIMIT 1) fc ON TRUE "
                    + "JOIN business_categories bc ON bc.slug = fc.category_slug WHERE")
                    + " GROUP BY bc.slug, bc.name_az, bc.name ORDER BY c DESC, name",
                    (rs, i) -> map("slug", rs.getString("slug"), "name", rs.getString("name"), "count", rs.getLong("c")), x.start(), x.end());
            return map("services", services, "categories", cats);
        });
    }
}
