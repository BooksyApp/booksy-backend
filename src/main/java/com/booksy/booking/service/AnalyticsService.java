package com.booksy.booking.service;

import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * Analytics reads over the appointments (and sales) tables — extracted from
 * {@code AnalyticsController} (#72). All SQL and assembly lives here; the
 * controller only binds request params and returns the result. Behaviour,
 * response shapes and the {@code ?timezone} / date-window defaults are unchanged.
 */
@Service
public class AnalyticsService {

    private final JdbcTemplate jdbc;

    public AnalyticsService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    // ── window helpers ──────────────────────────────────────────────────────

    /** [start,end] with the same defaults the controller used: last 30 days in {@code timezone} (UTC on a bad zone). */
    private LocalDate[] window(LocalDate startDate, LocalDate endDate, String timezone) {
        ZoneId tz;
        try { tz = ZoneId.of(timezone); } catch (Exception e) { tz = ZoneId.of("UTC"); }
        LocalDate start = startDate != null ? startDate : LocalDate.now(tz).minusDays(30);
        LocalDate end = endDate != null ? endDate : LocalDate.now(tz);
        return new LocalDate[]{start, end};
    }

    private LocalDate resolveStart(LocalDate startDate) {
        return startDate != null ? startDate : LocalDate.now().minusDays(30);
    }

    private LocalDate resolveEnd(LocalDate endDate) {
        return endDate != null ? endDate : LocalDate.now();
    }

    // ── /api/analytics/business/{id}/overview ───────────────────────────────

    public Map<String, Object> getOverview(int businessId, LocalDate startDate, LocalDate endDate, String timezone) {
        LocalDate[] w = window(startDate, endDate, timezone);
        LocalDate start = w[0], end = w[1];
        LocalDate prevStart = start.minusDays(ChronoUnit.DAYS.between(start, end) + 1);
        LocalDate prevEnd = start.minusDays(1);

        // #142: revenue comes from the sales table (discounts/tips included), joined to
        // appointments in the window. The sales table has existed since V1 — a real DB
        // error must surface, not be masked by a second query against appointments.price.
        // #169: period-over-period totals must come from the SAME source, so
        // revenueChange / averageTicketChange compare like with like.
        // Money and bookings are counted from their own tables. Revenue was sales joined to
        // the appointments dated in the window: it left out every sale without a booking
        // (walk-ins, products, gift cards), put a payment taken today under next month's
        // appointment date, and kept refunded sales — so Overview said 480 while the
        // Revenue tab, from the same sales, said 882.50. Both now read completed sales by
        // the day they were made.
        final String periodTotalsSql =
            "SELECT (SELECT COALESCE(SUM(s.total - COALESCE(s.tip_amount, 0)),0) FROM salon_sales s WHERE s.business_id = a0.bid "
            + "        AND s.sale_date BETWEEN a0.d1 AND a0.d2 AND s.status = 'COMPLETED') AS total_revenue, "
            + "     (SELECT COALESCE(AVG(s.total - COALESCE(s.tip_amount, 0)),0) FROM salon_sales s WHERE s.business_id = a0.bid "
            + "        AND s.sale_date BETWEEN a0.d1 AND a0.d2 AND s.status = 'COMPLETED') AS average_ticket, "
            + "     COUNT(DISTINCT a.id) FILTER (WHERE " + VisitCounting.ONCE_A + ") AS total_bookings, "
            + "     COUNT(DISTINCT LOWER(COALESCE(a.client_email, a.client_name, ''))) "
            + "       FILTER (WHERE COALESCE(a.client_email, a.client_name) IS NOT NULL) AS new_clients "
            + "FROM (SELECT ?::bigint AS bid, ?::date AS d1, ?::date AS d2) a0 "
            + "LEFT JOIN salon_appointments a ON a.business_id = a0.bid AND a.appointment_date BETWEEN a0.d1 AND a0.d2 "
            + "     AND a.status != 'CANCELLED' "
            + "GROUP BY a0.bid, a0.d1, a0.d2";

        Map<String, Object> current = jdbc.queryForMap(periodTotalsSql, businessId, start, end);
        Map<String, Object> prev = jdbc.queryForMap(periodTotalsSql, businessId, prevStart, prevEnd);

        // Daily revenue for the period
        List<Map<String, Object>> daily = jdbc.queryForList(
                "SELECT appointment_date AS date, COALESCE(SUM(price),0) AS revenue, " + VisitCounting.COUNT + " AS bookings " +
                "FROM salon_appointments WHERE business_id = ? AND appointment_date BETWEEN ? AND ? AND status != 'CANCELLED' " +
                "GROUP BY appointment_date ORDER BY appointment_date",
                businessId, start, end);

        // Top services
        List<Map<String, Object>> topServices = jdbc.queryForList(
                "SELECT service_id AS \"serviceId\", COALESCE(service_name, 'Unknown') AS \"serviceName\", " +
                "COUNT(*) AS bookings, COALESCE(SUM(price),0) AS revenue, 0 AS growth " +
                "FROM salon_appointments WHERE business_id = ? AND appointment_date BETWEEN ? AND ? AND status != 'CANCELLED' AND service_id > 0 " +
                "GROUP BY service_id, service_name ORDER BY bookings DESC LIMIT 10",
                businessId, start, end);

        // Top staff — JOIN staff table for real names; fall back to ID string if staff row is missing
        List<Map<String, Object>> topStaff = jdbc.queryForList(
                "SELECT a.staff_id AS \"staffId\", COALESCE(s.name, CAST(a.staff_id AS TEXT)) AS \"staffName\", " +
                "COUNT(*) AS bookings, COALESCE(SUM(a.price),0) AS revenue, 0 AS growth, COALESCE(AVG(a.price),0) AS \"averageTicket\" " +
                "FROM salon_appointments a LEFT JOIN staff s ON s.id = a.staff_id " +
                "WHERE a.business_id = ? AND a.appointment_date BETWEEN ? AND ? AND a.status != 'CANCELLED' AND a.staff_id > 0 " +
                "GROUP BY a.staff_id, s.name ORDER BY bookings DESC LIMIT 10",
                businessId, start, end);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("totalRevenue", current.get("total_revenue"));
        result.put("revenueChange", pctChange(current.get("total_revenue"), prev.get("total_revenue")));
        result.put("totalBookings", current.get("total_bookings"));
        result.put("bookingsChange", pctChange(current.get("total_bookings"), prev.get("total_bookings")));
        result.put("newClients", current.get("new_clients"));
        result.put("newClientsChange", pctChange(current.get("new_clients"), prev.get("new_clients")));
        result.put("averageTicket", current.get("average_ticket"));
        result.put("averageTicketChange", pctChange(current.get("average_ticket"), prev.get("average_ticket")));
        result.put("dailyRevenue", formatDailyRevenue(daily));
        result.put("topServices", topServices);
        result.put("topStaff", topStaff);
        result.put("revenueByCategory", List.of());
        result.put("clientGrowth", Map.of("totalClients", current.get("new_clients"), "newClientsThisPeriod", current.get("new_clients"), "returningClients", 0, "growthData", List.of()));
        // #41: this block was literal constants — confirmedBookings reused totalBookings,
        // so every booking counted as confirmed, and cancelled/noShow were hardcoded to 0
        // with empty trend data. The Overview tab therefore reported a 0% cancellation and
        // 0% no-show rate for every business, forever. getBookings already computes all of
        // it correctly from the same table; reuse that instead of a second, wrong copy.
        Map<String, Object> bookings = getBookings(businessId, startDate, endDate, timezone);
        Map<String, Object> bookingTrends = new LinkedHashMap<>();
        bookingTrends.put("totalBookings", bookings.get("totalBookings"));
        bookingTrends.put("confirmedBookings", bookings.get("confirmedBookings"));
        bookingTrends.put("cancelledBookings", bookings.get("cancelledBookings"));
        bookingTrends.put("noShowBookings", bookings.get("noShowBookings"));
        bookingTrends.put("cancellationRate", bookings.get("cancellationRate"));
        bookingTrends.put("noShowRate", bookings.get("noShowRate"));
        bookingTrends.put("trendData", bookings.get("bookingTrends"));
        bookingTrends.put("bookingsByStatus", bookings.get("bookingsByStatus"));
        bookingTrends.put("bookingsByDayOfWeek", bookings.get("bookingsByDayOfWeek"));
        result.put("bookingTrends", bookingTrends);
        result.put("staffPerformance", Map.of("staffDetails", topStaff, "totalStaffRevenue", current.get("total_revenue"), "totalStaffBookings", current.get("total_bookings"), "averageRevenuePerStaff", 0));
        return result;
    }

    // ── /api/analytics/business/{id}/revenue ────────────────────────────────

    public Map<String, Object> getRevenue(int businessId, LocalDate startDate, LocalDate endDate, String timezone) {
        LocalDate[] w = window(startDate, endDate, timezone);
        LocalDate start = w[0], end = w[1];

        // #40: every aggregate here summed appointments.price for status != 'CANCELLED',
        // so a NO_SHOW — money that was never collected — counted as revenue, and a
        // PENDING booking counted before anyone paid. Revenue is what the till took, so
        // it comes from completed sales. This also makes /revenue agree with /overview,
        // which already reads sales; the two used to contradict each other.
        //
        // Revenue is sales.total less the tip: the tip is the stylist's money (reported on
        // its own under Money → Tips), so counting it here overstated what the salon earned.
        // Keyed on sale_date rather than appointment_date — the day the money arrived.
        String salesWindow = "FROM salon_sales WHERE business_id = ? AND sale_date BETWEEN ? AND ? AND status = 'COMPLETED' ";

        // Per-DAY figures have to aggregate by day first. The old query averaged the
        // price of individual appointments and called the result avg_daily_revenue.
        Map<String, Object> totals = jdbc.queryForMap(
                "WITH d AS (SELECT sale_date, SUM(total - COALESCE(tip_amount, 0)) AS revenue " + salesWindow + "GROUP BY sale_date) " +
                "SELECT COALESCE(SUM(revenue),0) AS total_revenue, COALESCE(AVG(revenue),0) AS avg_daily_revenue, " +
                "COALESCE(MAX(revenue),0) AS peak_day_revenue, COALESCE(MIN(revenue),0) AS lowest_day_revenue FROM d",
                businessId, start, end);

        List<Map<String, Object>> byDay = jdbc.queryForList(
                "SELECT sale_date AS date, COALESCE(SUM(total - COALESCE(tip_amount, 0)),0) AS revenue, COUNT(*) AS bookings " +
                salesWindow + "GROUP BY sale_date ORDER BY sale_date",
                businessId, start, end);

        List<Map<String, Object>> byHour = jdbc.queryForList(
                "SELECT EXTRACT(HOUR FROM sale_time)::int AS hour, COALESCE(SUM(total - COALESCE(tip_amount, 0)),0) AS revenue, COUNT(*) AS bookings " +
                salesWindow + "GROUP BY hour ORDER BY hour",
                businessId, start, end);

        // #40: this grouped by payment_status, so the "payment method" breakdown showed
        // PAID / PENDING / UNKNOWN — statuses, not methods. The real CASH/CARD/SPLIT data
        // lives on sales.payment_method and this endpoint never touched it.
        List<Map<String, Object>> byPaymentMethod = jdbc.queryForList(
                "SELECT COALESCE(payment_method, 'UNKNOWN') AS \"paymentMethod\", COUNT(*) AS transactions, " +
                "COALESCE(SUM(total - COALESCE(tip_amount, 0)),0) AS revenue, 0.0 AS percentage " +
                salesWindow + "GROUP BY payment_method ORDER BY revenue DESC",
                businessId, start, end);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("totalRevenue", totals.get("total_revenue"));
        result.put("averageDailyRevenue", totals.get("avg_daily_revenue"));
        result.put("peakDayRevenue", totals.get("peak_day_revenue"));
        result.put("lowestDayRevenue", totals.get("lowest_day_revenue"));
        result.put("revenueByDay", formatDailyRevenue(byDay));
        result.put("revenueByHour", byHour);
        result.put("revenueByPaymentMethod", byPaymentMethod);
        result.put("revenueByDayOfWeek", Map.of());
        result.put("revenueGrowthRate", 0);
        result.put("revenueForecast", List.of());
        return result;
    }

    // ── /api/analytics/business/{id}/bookings ───────────────────────────────

    public Map<String, Object> getBookings(int businessId, LocalDate startDate, LocalDate endDate, String timezone) {
        LocalDate[] w = window(startDate, endDate, timezone);
        LocalDate start = w[0], end = w[1];

        Map<String, Object> totals = jdbc.queryForMap(
                "SELECT " + VisitCounting.COUNT + " AS total, " +
                VisitCounting.countWhere("status = 'CONFIRMED' OR status = 'COMPLETED'") + " AS confirmed, " +
                VisitCounting.countWhere("status = 'CANCELLED'") + " AS cancelled, " +
                VisitCounting.countWhere("status = 'NO_SHOW'") + " AS no_show " +
                "FROM salon_appointments WHERE business_id = ? AND appointment_date BETWEEN ? AND ?",
                businessId, start, end);

        List<Map<String, Object>> byDow = jdbc.queryForList(
                "SELECT TO_CHAR(appointment_date, 'Day') AS \"dayOfWeek\", " + VisitCounting.COUNT + " AS bookings, 0.0 AS percentage " +
                "FROM salon_appointments WHERE business_id = ? AND appointment_date BETWEEN ? AND ? AND status != 'CANCELLED' " +
                "GROUP BY TO_CHAR(appointment_date, 'Day'), EXTRACT(DOW FROM appointment_date) " +
                "ORDER BY EXTRACT(DOW FROM appointment_date)",
                businessId, start, end);

        List<Map<String, Object>> byHour = jdbc.queryForList(
                "SELECT EXTRACT(HOUR FROM start_time)::int AS hour, " + VisitCounting.COUNT + " AS bookings, 0.0 AS percentage " +
                "FROM salon_appointments WHERE business_id = ? AND appointment_date BETWEEN ? AND ? AND status != 'CANCELLED' " +
                "GROUP BY hour ORDER BY hour",
                businessId, start, end);

        List<Map<String, Object>> trends = jdbc.queryForList(
                "SELECT appointment_date::TEXT AS period, " + VisitCounting.COUNT + " AS bookings, " +
                VisitCounting.countWhere("status = 'CONFIRMED' OR status = 'COMPLETED'") + " AS confirmed, " +
                VisitCounting.countWhere("status = 'CANCELLED'") + " AS cancelled, " +
                VisitCounting.countWhere("status = 'NO_SHOW'") + " AS \"noShow\" " +
                "FROM salon_appointments WHERE business_id = ? AND appointment_date BETWEEN ? AND ? " +
                "GROUP BY appointment_date ORDER BY appointment_date",
                businessId, start, end);

        long total = toLong(totals.get("total"));
        long cancelled = toLong(totals.get("cancelled"));
        long noShow = toLong(totals.get("no_show"));

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("totalBookings", total);
        result.put("confirmedBookings", toLong(totals.get("confirmed")));
        result.put("cancelledBookings", cancelled);
        result.put("noShowBookings", noShow);
        result.put("cancellationRate", total > 0 ? (double) cancelled / total * 100 : 0);
        result.put("noShowRate", total > 0 ? (double) noShow / total * 100 : 0);
        result.put("confirmationRate", total > 0 ? (double) toLong(totals.get("confirmed")) / total * 100 : 0);
        result.put("bookingsByDayOfWeek", byDow);
        result.put("bookingsByHour", byHour);
        result.put("bookingTrends", trends);
        // #41: Map.of rejects a null value with an NPE, and this took totals.get("confirmed")
        // straight from the row. Every other line here already goes through toLong; this
        // one did not, so a row missing that column took the endpoint down with a 500
        // instead of reporting zero. Same normalisation as its neighbours.
        result.put("bookingsByStatus", Map.of("TOTAL", total, "CONFIRMED", toLong(totals.get("confirmed")),
                "CANCELLED", cancelled, "NO_SHOW", noShow));
        result.put("averageBookingsPerDay", 0);
        result.put("peakDayBookings", 0);
        result.put("cancellationReasons", List.of());
        return result;
    }

    // ── /api/analytics/business/{id}/client-sources ─────────────────────────

    /**
     * R02 "booqi brought you X clients". A client is counted once, by the channel of their
     * first booking at this salon: a first booking from booqi's marketplace is a client booqi
     * brought; one from the salon's own link or QR code is the salon's own client booking online
     * (counted by any booking through those channels, the first or a later one). Cancelled
     * bookings do not count. The window is by booking time (created_at), not visit date: the
     * card says what came in, and a booking made today for next month came in today.
     */
    private static final String CLIENT_SOURCES_SQL =
            "WITH k AS (SELECT COALESCE('e:' || NULLIF(LOWER(TRIM(a.client_email)), ''), "
            + "'p:' || NULLIF(regexp_replace(COALESCE(a.client_phone, ''), '[^0-9]', '', 'g'), ''), "
            + "'n:' || NULLIF(LOWER(TRIM(a.client_name)), '')) AS ck, a.id, a.created_at, a.booking_source "
            + "FROM salon_appointments a WHERE a.business_id = ? AND a.status <> 'CANCELLED'), "
            + "firsts AS (SELECT DISTINCT ON (ck) ck, booking_source, created_at FROM k WHERE ck IS NOT NULL "
            + "ORDER BY ck, created_at, id) "
            + "SELECT (SELECT COUNT(*) FROM firsts WHERE booking_source = 'web_marketplace') AS booqi_all, "
            + "(SELECT COUNT(*) FROM firsts WHERE booking_source = 'web_marketplace' "
            + "  AND created_at >= NOW() - INTERVAL '30 days') AS booqi_30, "
            + "(SELECT COUNT(DISTINCT ck) FROM k WHERE booking_source IN ('web_link', 'qr')) AS own_all, "
            + "(SELECT COUNT(DISTINCT ck) FROM k WHERE booking_source IN ('web_link', 'qr') "
            + "  AND created_at >= NOW() - INTERVAL '30 days') AS own_30";

    public Map<String, Object> getClientSources(int businessId) {
        Map<String, Object> r = jdbc.queryForMap(CLIENT_SOURCES_SQL, businessId);
        Map<String, Object> last30 = new LinkedHashMap<>();
        last30.put("booqiClients", toLong(r.get("booqi_30")));
        last30.put("ownOnlineClients", toLong(r.get("own_30")));
        Map<String, Object> allTime = new LinkedHashMap<>();
        allTime.put("booqiClients", toLong(r.get("booqi_all")));
        allTime.put("ownOnlineClients", toLong(r.get("own_all")));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("last30Days", last30);
        out.put("allTime", allTime);
        return out;
    }

    // ── /api/analytics/business/{id}/clients ────────────────────────────────

    public Map<String, Object> getClients(int businessId, LocalDate startDate, LocalDate endDate, String timezone) {
        LocalDate[] w = window(startDate, endDate, timezone);
        LocalDate start = w[0], end = w[1];

        // #175: distinct clients seen in [start, end].
        long total = toLong(jdbc.queryForObject(
                "SELECT COUNT(DISTINCT COALESCE(LOWER(client_email), LOWER(client_name))) " +
                "FROM salon_appointments WHERE business_id = ? AND status != 'CANCELLED' " +
                "AND appointment_date BETWEEN ? AND ? AND COALESCE(client_email, client_name) IS NOT NULL",
                Long.class, businessId, start, end));

        // #175: "returning" = clients in this period who ALSO had a non-cancelled
        // appointment before the period started. The old query put the "date < start"
        // filter inside a query already bounded by "date BETWEEN start AND end", so it
        // could never match and returningClients was always 0.
        long returningBase = toLong(jdbc.queryForObject(
                "SELECT COUNT(*) FROM (" +
                "  SELECT COALESCE(LOWER(client_email), LOWER(client_name)) AS k FROM salon_appointments " +
                "  WHERE business_id = ? AND status != 'CANCELLED' AND appointment_date BETWEEN ? AND ? " +
                "    AND COALESCE(client_email, client_name) IS NOT NULL " +
                "  INTERSECT " +
                "  SELECT COALESCE(LOWER(client_email), LOWER(client_name)) FROM salon_appointments " +
                "  WHERE business_id = ? AND status != 'CANCELLED' AND appointment_date < ? " +
                "    AND COALESCE(client_email, client_name) IS NOT NULL" +
                ") t",
                Long.class, businessId, start, end, businessId, start));

        List<Map<String, Object>> topClients = jdbc.queryForList(
                // One row per person, not per name: grouping by client_name merged every
                // "Anna" into one top client. Spent is what the till took for visits that
                // happened (a future booking has not been paid for), and the last visit is
                // a real number of days instead of the constant 0 it used to be.
                "SELECT MAX(COALESCE(client_id, 0)) AS \"clientId\", MAX(client_name) AS \"clientName\", "
                + "COUNT(*) AS \"totalBookings\", "
                + "COALESCE(SUM(COALESCE((SELECT SUM(s.total - COALESCE(s.tip_amount, 0)) FROM salon_sales s WHERE s.appointment_id = salon_appointments.id), price)) "
                + "  FILTER (WHERE status = 'COMPLETED'), 0) AS \"totalSpent\", "
                + "COALESCE(CURRENT_DATE - MAX(appointment_date) FILTER (WHERE status = 'COMPLETED' "
                + "  AND appointment_date <= CURRENT_DATE), 0) AS \"lastVisitDaysAgo\", "
                + "COALESCE(AVG(COALESCE((SELECT SUM(s.total - COALESCE(s.tip_amount, 0)) FROM salon_sales s WHERE s.appointment_id = salon_appointments.id), price)) "
                + "  FILTER (WHERE status = 'COMPLETED'), 0) AS \"averageTicket\" " +
                "FROM salon_appointments WHERE business_id = ? AND appointment_date BETWEEN ? AND ? AND status != 'CANCELLED' AND client_name IS NOT NULL " +
                "GROUP BY COALESCE('c:' || NULLIF(client_id, 0)::text, 'e:' || LOWER(NULLIF(TRIM(client_email), '')), "
                + "'p:' || NULLIF(TRIM(client_phone), ''), 'n:' || LOWER(client_name)) "
                + "ORDER BY \"totalSpent\" DESC LIMIT 10",
                businessId, start, end);

        long returning = Math.min(total, returningBase);
        long newC = Math.max(0, total - returning);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("totalClients", total);
        result.put("newClients", newC);
        result.put("returningClients", returning);
        result.put("retentionRate", total > 0 ? (double) (total - newC) / total * 100 : 0);
        result.put("newClientRate", total > 0 ? (double) newC / total * 100 : 0);
        result.put("clientGrowth", List.of());
        result.put("topClients", topClients);
        result.put("averageClientValue", 0);
        result.put("averageVisitsPerClient", 0);
        result.put("clientSegments", List.of());
        result.put("activeClients", total);
        result.put("inactiveClients", 0);
        return result;
    }

    // ── /api/analytics/business/{id}/services ───────────────────────────────

    public Map<String, Object> getServices(int businessId, LocalDate startDate, LocalDate endDate, String timezone) {
        LocalDate[] w = window(startDate, endDate, timezone);
        LocalDate start = w[0], end = w[1];

        List<Map<String, Object>> servicePerf = jdbc.queryForList(
                "SELECT service_id AS \"serviceId\", COALESCE(service_name,'Unknown') AS \"serviceName\", '' AS \"categoryName\", " +
                "COUNT(*) AS bookings, COALESCE(SUM(price),0) AS revenue, COALESCE(AVG(price),0) AS \"averagePrice\", " +
                "0 AS \"averageDuration\", COUNT(*) AS \"popularityScore\", 0.0 AS \"revenuePercentage\" " +
                "FROM salon_appointments WHERE business_id = ? AND appointment_date BETWEEN ? AND ? AND status != 'CANCELLED' AND service_id > 0 " +
                "GROUP BY service_id, service_name ORDER BY bookings DESC",
                businessId, start, end);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("servicePerformance", servicePerf);
        result.put("categoryPerformance", List.of());
        result.put("averageServicePrice", 0);
        result.put("mostPopularServiceId", servicePerf.isEmpty() ? 0 : servicePerf.get(0).get("serviceId"));
        result.put("mostPopularServiceName", servicePerf.isEmpty() ? "" : servicePerf.get(0).get("serviceName"));
        result.put("highestRevenueServiceId", servicePerf.isEmpty() ? 0 : servicePerf.get(0).get("serviceId"));
        result.put("highestRevenueServiceName", servicePerf.isEmpty() ? "" : servicePerf.get(0).get("serviceName"));
        result.put("serviceTrends", List.of());
        result.put("servicesByCategory", Map.of());
        return result;
    }

    // ── real metrics (#291: replaced the hardcoded stubs) ──────────────────

    public Map<String, Object> getPerformance(int businessId, LocalDate startDate, LocalDate endDate) {
        LocalDate start = resolveStart(startDate);
        LocalDate end = resolveEnd(endDate);
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT a.staff_id AS \"staffId\", s.name AS \"staffName\", "
                + "COUNT(*) FILTER (WHERE a.status <> 'CANCELLED') AS bookings, "
                + "COUNT(*) FILTER (WHERE a.status = 'COMPLETED') AS completed, "
                + "COUNT(*) FILTER (WHERE a.status = 'NO_SHOW') AS \"noShow\", "
                + "COALESCE(SUM(a.price) FILTER (WHERE a.status <> 'CANCELLED'), 0) AS revenue "
                + "FROM salon_appointments a LEFT JOIN staff s ON s.id = a.staff_id "
                + "WHERE a.business_id = ? AND a.appointment_date BETWEEN ? AND ? AND a.staff_id IS NOT NULL "
                + "GROUP BY a.staff_id, s.name ORDER BY revenue DESC",
                businessId, start, end);
        double totalRevenue = 0;
        long totalBookings = 0;
        for (Map<String, Object> r : rows) {
            long b = toLong(r.get("bookings"));
            long done = toLong(r.get("completed"));
            r.put("completionRate", b == 0 ? 0.0 : Math.round(done * 1000.0 / b) / 10.0);
            totalRevenue += toDouble(r.get("revenue"));
            totalBookings += b;
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("staffDetails", rows);
        result.put("totalStaffRevenue", totalRevenue);
        result.put("totalStaffBookings", totalBookings);
        result.put("averageRevenuePerStaff", rows.isEmpty() ? 0.0 : Math.round(totalRevenue * 100.0 / rows.size()) / 100.0);
        return result;
    }

    public Map<String, Object> getCancellations(int businessId, LocalDate startDate, LocalDate endDate) {
        LocalDate start = resolveStart(startDate);
        LocalDate end = resolveEnd(endDate);
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT appointment_date AS date, COUNT(*) AS cancellations " +
                "FROM salon_appointments WHERE business_id = ? AND appointment_date BETWEEN ? AND ? AND status = 'CANCELLED' AND " + VisitCounting.ONCE + " " +
                "GROUP BY appointment_date ORDER BY appointment_date",
                businessId, start, end);
        return Map.of("cancellationsByDay", rows, "totalCancellations", rows.stream().mapToLong(r -> toLong(r.get("cancellations"))).sum());
    }

    public Map<String, Object> getPeakHours(int businessId, LocalDate startDate, LocalDate endDate) {
        LocalDate start = resolveStart(startDate);
        LocalDate end = resolveEnd(endDate);
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT EXTRACT(HOUR FROM start_time)::int AS hour, " + VisitCounting.COUNT + " AS bookings " +
                "FROM salon_appointments WHERE business_id = ? AND appointment_date BETWEEN ? AND ? AND status != 'CANCELLED' " +
                "GROUP BY hour ORDER BY bookings DESC",
                businessId, start, end);
        return Map.of("peakHours", rows);
    }

    public Map<String, Object> getCustomerRetention(int businessId, LocalDate startDate, LocalDate endDate) {
        LocalDate start = resolveStart(startDate);
        LocalDate end = resolveEnd(endDate);
        // A "returning" client has ≥ 2 non-cancelled appointments in the window,
        // keyed on email → phone → name (walk-ins have no client row).
        Map<String, Object> row = jdbc.queryForMap(
                "SELECT COUNT(*) AS total, COUNT(*) FILTER (WHERE cnt >= 2) AS returning FROM ("
                + "  SELECT COALESCE(NULLIF(lower(client_email), ''), NULLIF(client_phone, ''), client_name) AS k, COUNT(*) AS cnt "
                + "  FROM salon_appointments WHERE business_id = ? AND appointment_date BETWEEN ? AND ? "
                + "  AND status <> 'CANCELLED' AND COALESCE(client_email, client_phone, client_name) IS NOT NULL "
                + "  GROUP BY k) t",
                businessId, start, end);
        long total = toLong(row.get("total"));
        long returning = toLong(row.get("returning"));
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("totalClients", total);
        result.put("returningClients", returning);
        result.put("retentionRate", total == 0 ? 0.0 : Math.round(returning * 1000.0 / total) / 10.0);
        return result;
    }

    public Map<String, Object> getProfitability(int businessId, LocalDate startDate, LocalDate endDate) {
        LocalDate start = resolveStart(startDate);
        LocalDate end = resolveEnd(endDate);
        Map<String, Object> totals = jdbc.queryForMap(
                "SELECT COALESCE(SUM(price),0) AS revenue FROM salon_appointments WHERE business_id = ? AND appointment_date BETWEEN ? AND ? AND status != 'CANCELLED'",
                businessId, start, end);
        return Map.of("totalRevenue", totals.get("revenue"), "estimatedProfit", totals.get("revenue"), "profitMargin", 0);
    }

    public Map<String, Object> getPaymentMethods(int businessId, LocalDate startDate, LocalDate endDate) {
        LocalDate start = resolveStart(startDate);
        LocalDate end = resolveEnd(endDate);
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT COALESCE(payment_method, 'UNKNOWN') AS method, COUNT(*) AS transactions, "
                + "COALESCE(SUM(total - COALESCE(tip_amount, 0)), 0) AS revenue "
                + "FROM salon_sales WHERE business_id = ? AND sale_date BETWEEN ? AND ? AND status <> 'CANCELLED' "
                + "GROUP BY payment_method ORDER BY revenue DESC",
                businessId, start, end);
        double totalRevenue = rows.stream().mapToDouble(r -> toDouble(r.get("revenue"))).sum();
        for (Map<String, Object> r : rows) {
            r.put("percentage", totalRevenue == 0 ? 0.0
                    : Math.round(toDouble(r.get("revenue")) * 1000.0 / totalRevenue) / 10.0);
        }
        return Map.of("paymentMethods", rows, "totalRevenue", totalRevenue);
    }

    // #291: the endpoints below still return an empty shape — each needs data the
    // app doesn't capture yet (check-in times for wait-time, acquisition channel,
    // a cost model for profit, a forecasting model). Left as documented stubs.

    public Map<String, Object> getSeasonal(int businessId, LocalDate startDate, LocalDate endDate) {
        LocalDate start = resolveStart(startDate);
        LocalDate end = resolveEnd(endDate);
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT TO_CHAR(appointment_date, 'YYYY-MM') AS period, " +
                VisitCounting.COUNT + " AS bookings, COALESCE(SUM(price), 0) AS revenue, " +
                VisitCounting.countWhere("status = 'NO_SHOW'") + " AS no_shows, " +
                VisitCounting.countWhere("status = 'CANCELLED'") + " AS cancellations " +
                "FROM salon_appointments WHERE business_id = ? AND appointment_date BETWEEN ? AND ? " +
                "GROUP BY TO_CHAR(appointment_date, 'YYYY-MM') ORDER BY period",
                businessId, start, end);
        return Map.of("seasonal", rows);
    }

    public Map<String, Object> getServiceDuration(int businessId, LocalDate startDate, LocalDate endDate) {
        LocalDate start = resolveStart(startDate);
        LocalDate end = resolveEnd(endDate);
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT s.id AS \"serviceId\", COALESCE(s.name, 'Unknown') AS \"serviceName\", " +
                "COALESCE(cat.name, 'Uncategorized') AS \"categoryName\", " +
                "COUNT(*) AS bookings, COALESCE(SUM(a.price), 0) AS revenue, " +
                "COALESCE(AVG(a.price), 0) AS \"averagePrice\", " +
                "ROUND(AVG(CASE WHEN a.start_time IS NOT NULL AND a.end_time IS NOT NULL " +
                "THEN EXTRACT(EPOCH FROM (a.end_time::time - a.start_time::time)) / 60 END), 1) AS \"averageDurationMinutes\", " +
                "ROUND(AVG(a.price), 2) AS \"averageTicket\" " +
                "FROM salon_appointments a LEFT JOIN services s ON s.id = a.service_id " +
                "LEFT JOIN categories cat ON cat.id = s.category_id " +
                "WHERE a.business_id = ? AND a.appointment_date BETWEEN ? AND ? AND a.status != 'CANCELLED' AND a.service_id > 0 " +
                "GROUP BY s.id, s.name, cat.name ORDER BY bookings DESC",
                businessId, start, end);
        return Map.of("durations", rows);
    }

    public Map<String, Object> getWaitTimes(int businessId, LocalDate startDate, LocalDate endDate) {
        LocalDate start = resolveStart(startDate);
        LocalDate end = resolveEnd(endDate);
        // Wait time proxy: gap between consecutive appointments per staff per day
        // (time from previous appointment end to current appointment start).
        // Returns busiest hours as peak hours since true wait time requires check-in time.
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT EXTRACT(HOUR FROM start_time)::int AS hour, " + VisitCounting.COUNT + " AS bookings, " +
                "COALESCE(SUM(price), 0) AS revenue, " +
                "ROUND(AVG(price), 2) AS avg_ticket " +
                "FROM salon_appointments WHERE business_id = ? AND appointment_date BETWEEN ? AND ? " +
                "AND status != 'CANCELLED' AND start_time IS NOT NULL " +
                "GROUP BY EXTRACT(HOUR FROM start_time) ORDER BY bookings DESC",
                businessId, start, end);
        return Map.of("peakHours", rows);
    }

    public Map<String, Object> getCustomerAcquisition(int businessId, LocalDate startDate, LocalDate endDate) {
        LocalDate start = resolveStart(startDate);
        LocalDate end = resolveEnd(endDate);
        // Acquisition channels are not tracked per-appointment in the DB.
        // Return breakdown by referral source where available:
        // - direct: no referral code / unknown source
        // - organic: bookings that came through public studio listings
        // Since we cannot distinguish, return total with note.
        long total = toLong(jdbc.queryForObject(
                "SELECT COUNT(*) FROM salon_appointments WHERE business_id = ? AND appointment_date BETWEEN ? AND ? " +
                "AND status != 'CANCELLED'",
                Long.class, businessId, start, end));
        return Map.of("acquisitionChannels", List.of(
                Map.of("channel", "direct", "bookings", total, "percentage", 100.0),
                Map.of("channel", "unknown", "bookings", 0, "percentage", 0.0)
        ));
    }

    public Map<String, Object> getServiceBundles(int businessId, LocalDate startDate, LocalDate endDate) {
        LocalDate start = resolveStart(startDate);
        LocalDate end = resolveEnd(endDate);
        // Group services by category as a proxy for bundles.
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT COALESCE(cat.name, 'Uncategorized') AS \"categoryName\", " +
                "COUNT(DISTINCT a.service_id) AS serviceCount, " +
                "COUNT(*) AS bookings, COALESCE(SUM(a.price), 0) AS revenue, " +
                "ROUND(COALESCE(SUM(a.price), 0) * 100.0 / NULLIF(SUM(SUM(a.price)) OVER (), 0), 1) AS \"revenuePercentage\" " +
                "FROM salon_appointments a LEFT JOIN services s ON s.id = a.service_id " +
                "LEFT JOIN categories cat ON cat.id = s.category_id " +
                "WHERE a.business_id = ? AND a.appointment_date BETWEEN ? AND ? AND a.status != 'CANCELLED' AND a.service_id > 0 " +
                "GROUP BY cat.name ORDER BY revenue DESC",
                businessId, start, end);
        return Map.of("bundles", rows);
    }

    public Map<String, Object> getGrowthForecast(int businessId, LocalDate startDate, LocalDate endDate) {
        LocalDate start = resolveStart(startDate);
        LocalDate end = resolveEnd(endDate);
        // Simple linear trend: average daily revenue over the period, projected forward 30 days.
        List<Map<String, Object>> daily = jdbc.queryForList(
                "SELECT appointment_date AS date, COALESCE(SUM(price), 0) AS revenue " +
                "FROM salon_appointments WHERE business_id = ? AND appointment_date BETWEEN ? AND ? AND status != 'CANCELLED' " +
                "GROUP BY appointment_date ORDER BY date",
                businessId, start, end);
        double totalRevenue = 0;
        for (Map<String, Object> r : daily) totalRevenue += toDouble(r.get("revenue"));
        long days = ChronoUnit.DAYS.between(start, end) + 1;
        double avgDaily = days > 0 ? totalRevenue / days : 0;
        List<Map<String, Object>> forecast = new ArrayList<>();
        for (int i = 1; i <= 30; i++) {
            LocalDate d = end.plusDays(i);
            Map<String, Object> f = new LinkedHashMap<>();
            f.put("period", d.toString());
            f.put("forecastedRevenue", Math.round(avgDaily * 100.0) / 100.0);
            f.put("confidenceLevel", 0.5);  // naive extrapolation — low confidence
            forecast.add(f);
        }
        return Map.of("forecast", forecast);
    }

    public Map<String, Object> getBookingLeadTime(int businessId, LocalDate startDate, LocalDate endDate) {
        LocalDate start = resolveStart(startDate);
        LocalDate end = resolveEnd(endDate);
        // Lead time = days between when a booking was created (created_at)
        // and the appointment date. Falls back to 0 when created_at is missing.
        Map<String, Object> row = jdbc.queryForMap(
                "SELECT COALESCE(ROUND(AVG(appointment_date - created_at::date), 1), 0) AS avg_lead_days, " +
                "COALESCE(MIN(appointment_date - created_at::date), 0) AS min_lead_days, " +
                "COALESCE(MAX(appointment_date - created_at::date), 0) AS max_lead_days " +
                "FROM salon_appointments WHERE business_id = ? AND appointment_date BETWEEN ? AND ? " +
                "AND status <> 'CANCELLED' AND created_at IS NOT NULL " +
                "AND appointment_date >= created_at::date",
                businessId, start, end);
        return Map.of("averageLeadTimeDays", row.get("avg_lead_days"),
                "minLeadTimeDays", row.get("min_lead_days"),
                "maxLeadTimeDays", row.get("max_lead_days"));
    }

    public Map<String, Object> getRevenuePerHour(int businessId, LocalDate startDate, LocalDate endDate) {
        LocalDate start = resolveStart(startDate);
        LocalDate end = resolveEnd(endDate);
        // Revenue grouped by hour of day (using appointment start_time).
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT EXTRACT(HOUR FROM start_time)::int AS hour, " +
                "COALESCE(SUM(price), 0) AS revenue, COUNT(*) AS bookings, " +
                "ROUND(AVG(price), 2) AS avgTicket " +
                "FROM salon_appointments WHERE business_id = ? AND appointment_date BETWEEN ? AND ? " +
                "AND status != 'CANCELLED' AND start_time IS NOT NULL " +
                "GROUP BY EXTRACT(HOUR FROM start_time) ORDER BY hour",
                businessId, start, end);
        return Map.of("revenuePerHour", rows);
    }

    // ── private helpers ─────────────────────────────────────────────────────

    private List<Map<String, Object>> formatDailyRevenue(List<Map<String, Object>> rows) {
        List<Map<String, Object>> result = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            Map<String, Object> r = new LinkedHashMap<>();
            Object d = row.get("date");
            r.put("date", d != null ? d.toString() : "");
            r.put("revenue", row.getOrDefault("revenue", 0));
            r.put("bookings", row.getOrDefault("bookings", 0));
            result.add(r);
        }
        return result;
    }

    private double pctChange(Object current, Object previous) {
        double c = toDouble(current);
        double p = toDouble(previous);
        if (p == 0) return c > 0 ? 100.0 : 0.0;
        return (c - p) / p * 100.0;
    }

    private double toDouble(Object v) {
        if (v == null) return 0.0;
        if (v instanceof Number) return ((Number) v).doubleValue();
        try { return Double.parseDouble(v.toString()); } catch (NumberFormatException e) { return 0.0; }
    }

    private long toLong(Object v) {
        if (v == null) return 0L;
        if (v instanceof Number) return ((Number) v).longValue();
        try { return Long.parseLong(v.toString()); } catch (NumberFormatException e) { return 0L; }
    }

    /**
     * What the salon's offers cost it, and what they brought in.
     *
     * A discount is easy to give and impossible to argue about afterwards without this:
     * the only honest questions are how much was given away, how many bookings would
     * probably not have happened otherwise, and which services carried it. The answer is
     * built from `list_price`, recorded when each booking was priced — comparing against
     * today's menu would let a price rise rewrite last month's sale.
     */
    public Map<String, Object> getDiscountImpact(int businessId, LocalDate startDate, LocalDate endDate,
                                                 String timezone) {
        LocalDate[] w = window(startDate, endDate, timezone);
        LocalDate start = w[0], end = w[1];

        Map<String, Object> out = new java.util.LinkedHashMap<>();

        out.put("totals", firstRow(
                "SELECT COUNT(*) FILTER (WHERE list_price IS NOT NULL) AS discounted_bookings, "
                + "COUNT(*) AS bookings, "
                + "COALESCE(SUM(list_price - price) FILTER (WHERE list_price IS NOT NULL), 0) AS given_away, "
                + "COALESCE(SUM(price) FILTER (WHERE list_price IS NOT NULL), 0) AS discounted_revenue, "
                + "COALESCE(SUM(price), 0) AS revenue "
                + "FROM salon_appointments WHERE business_id = ? AND appointment_date BETWEEN ? AND ? "
                + "AND status <> 'CANCELLED'",
                businessId, start, end));

        out.put("byMonth", rows(
                "SELECT to_char(date_trunc('month', appointment_date), 'YYYY-MM') AS month, "
                + "COUNT(*) FILTER (WHERE list_price IS NOT NULL) AS discounted_bookings, "
                + "COALESCE(SUM(list_price - price) FILTER (WHERE list_price IS NOT NULL), 0) AS given_away, "
                + "COALESCE(SUM(price), 0) AS revenue "
                + "FROM salon_appointments WHERE business_id = ? AND appointment_date BETWEEN ? AND ? "
                + "AND status <> 'CANCELLED' GROUP BY 1 ORDER BY 1",
                businessId, start, end));

        out.put("byService", rows(
                "SELECT COALESCE(a.service_name, 'Service') AS service, "
                + "COUNT(*) AS bookings, "
                + "COALESCE(SUM(a.list_price - a.price), 0) AS given_away, "
                + "COALESCE(SUM(a.price), 0) AS revenue, "
                + "ROUND(AVG(100.0 * (a.list_price - a.price) / NULLIF(a.list_price, 0)), 1) AS average_percent "
                + "FROM salon_appointments a WHERE a.business_id = ? AND a.appointment_date BETWEEN ? AND ? "
                + "AND a.status <> 'CANCELLED' AND a.list_price IS NOT NULL "
                + "GROUP BY 1 ORDER BY given_away DESC LIMIT 20",
                businessId, start, end));

        // New faces are the case for a discount. A sale that only ever reaches people who
        // were coming anyway is a price cut, not marketing.
        out.put("newClients", firstRow(
                "WITH first_visit AS ("
                + "  SELECT LOWER(client_email) AS email, MIN(appointment_date) AS started "
                + "  FROM salon_appointments WHERE business_id = ? AND client_email IS NOT NULL "
                + "  AND status <> 'CANCELLED' GROUP BY LOWER(client_email)"
                + ") "
                + "SELECT COUNT(*) FILTER (WHERE a.list_price IS NOT NULL "
                + "        AND date_trunc('month', a.appointment_date) = date_trunc('month', f.started)) AS on_offer, "
                + "COUNT(*) FILTER (WHERE date_trunc('month', a.appointment_date) = date_trunc('month', f.started)) "
                + "        AS all_first_visits "
                + "FROM salon_appointments a JOIN first_visit f ON f.email = LOWER(a.client_email) "
                + "WHERE a.business_id = ? AND a.appointment_date BETWEEN ? AND ? AND a.status <> 'CANCELLED'",
                businessId, businessId, start, end));

        return out;
    }


    /**
     * What late cancellations and no-shows cost, and what the policy recorded for them.
     *
     * Both numbers matter and they are different: the fee is what the salon may ask for,
     * the lost revenue is the appointment that did not happen. A salon with a policy it
     * never collects on is still worth showing — the point of the page is to make the
     * cost of an empty chair visible enough to act on.
     */
    public Map<String, Object> getNoShowImpact(int businessId, LocalDate startDate, LocalDate endDate,
                                               String timezone) {
        LocalDate[] w = window(startDate, endDate, timezone);
        LocalDate start = w[0], end = w[1];

        Map<String, Object> out = new java.util.LinkedHashMap<>();

        out.put("totals", firstRow(
                "SELECT COUNT(*) FILTER (WHERE status = 'NO_SHOW') AS no_shows, "
                + "COUNT(*) FILTER (WHERE status = 'CANCELLED') AS cancellations, "
                + "COUNT(*) AS bookings, "
                // The chair that stayed empty, whatever was charged for it.
                + "COALESCE(SUM(price) FILTER (WHERE status IN ('NO_SHOW', 'CANCELLED')), 0) AS lost_revenue, "
                + "COALESCE(SUM(cancellation_fee), 0) AS fees_recorded, "
                + "COUNT(*) FILTER (WHERE cancellation_fee IS NOT NULL) AS fees_count "
                + "FROM salon_appointments WHERE business_id = ? AND appointment_date BETWEEN ? AND ?",
                businessId, start, end));

        out.put("byMonth", rows(
                "SELECT to_char(date_trunc('month', appointment_date), 'YYYY-MM') AS month, "
                + "COUNT(*) FILTER (WHERE status = 'NO_SHOW') AS no_shows, "
                + "COUNT(*) FILTER (WHERE status = 'CANCELLED') AS cancellations, "
                + "COALESCE(SUM(cancellation_fee), 0) AS fees_recorded "
                + "FROM salon_appointments WHERE business_id = ? AND appointment_date BETWEEN ? AND ? "
                + "GROUP BY 1 ORDER BY 1",
                businessId, start, end));

        // The same person, repeatedly. One no-show is an accident; four is a decision, and
        // it is the salon's to make about whether to keep taking their bookings.
        out.put("repeatOffenders", rows(
                "SELECT COALESCE(client_name, client_email, 'Unknown') AS client, client_email, "
                + "COUNT(*) FILTER (WHERE status = 'NO_SHOW') AS no_shows, "
                + "COUNT(*) FILTER (WHERE status = 'CANCELLED') AS cancellations, "
                + "COALESCE(SUM(cancellation_fee), 0) AS fees_recorded, "
                + "MAX(appointment_date) AS latest "
                + "FROM salon_appointments WHERE business_id = ? AND appointment_date BETWEEN ? AND ? "
                + "AND status IN ('NO_SHOW', 'CANCELLED') "
                + "GROUP BY 1, 2 HAVING COUNT(*) FILTER (WHERE status = 'NO_SHOW') >= 2 "
                + "ORDER BY no_shows DESC LIMIT 20",
                businessId, start, end));

        out.put("recent", rows(
                "SELECT public_id AS id, appointment_date, start_time, status, service_name, client_name, "
                + "price, cancellation_fee "
                + "FROM salon_appointments WHERE business_id = ? AND appointment_date BETWEEN ? AND ? "
                + "AND status IN ('NO_SHOW', 'CANCELLED') "
                + "ORDER BY appointment_date DESC, start_time DESC LIMIT 25",
                businessId, start, end));

        // Whether there is a policy at all, so the page can say "you have none" rather
        // than showing four zeroes and leaving the salon to work out why.
        out.put("policy", firstRow(
                "SELECT COALESCE(cancellation_window_hours, 0) AS window_hours, "
                + "COALESCE(late_cancellation_fee, 0) AS late_fee FROM businesses WHERE id = ?",
                businessId));

        return out;
    }

    /** One row or null, so an empty period reads as empty rather than throwing. */
    private Map<String, Object> firstRow(String sql, Object... args) {
        try {
            List<Map<String, Object>> found = jdbc.queryForList(sql, args);
            return found.isEmpty() ? null : found.get(0);
        } catch (Exception e) {
            return null;
        }
    }

    private List<Map<String, Object>> rows(String sql, Object... args) {
        try {
            return jdbc.queryForList(sql, args);
        } catch (Exception e) {
            return List.of();
        }
    }
}
