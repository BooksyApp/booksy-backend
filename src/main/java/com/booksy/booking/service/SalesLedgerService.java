package com.booksy.booking.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Date;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * HUB-V3 payments ledger: every payment the salon took in a period, in one list — till sales
 * with their tenders (cash, card, gift card, wallet, online…), what was refunded, what the client
 * still owes on account, plus online gift card and wallet top-up purchases — with a total per day
 * and per method.
 *
 * <p>Salon-scoped ({@code business_id = ?} first in every statement; the route is under the tenant
 * filter) and date-bounded on the (business_id, sale_date) index; a request spans at most 366 days
 * and returns at most {@link #MAX_ROWS} rows (the totals still cover the whole period).
 */
@Service
public class SalesLedgerService {

    static final int MAX_ROWS = 500;

    /** Statuses the hub filters by. */
    public static final List<String> STATUSES = List.of("PAID", "PARTIAL", "OWED", "REFUNDED", "PART_REFUNDED", "VOID");

    private static final com.fasterxml.jackson.databind.ObjectMapper JSON = new com.fasterxml.jackson.databind.ObjectMapper();

    private final JdbcTemplate jdbc;

    public SalesLedgerService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Map<String, Object> ledger(long businessId, LocalDate from, LocalDate to, String method, Long staffId,
                                      String status, String query) {
        LocalDate end = to != null ? to : LocalDate.now();
        LocalDate start = from != null ? from : end.minusDays(6);
        if (start.isAfter(end)) start = end;
        if (ChronoUnit.DAYS.between(start, end) > 366) start = end.minusDays(366);
        String m = method == null || method.isBlank() ? null : method.trim().toUpperCase(Locale.ROOT);
        String st = status == null || status.isBlank() ? null : status.trim().toUpperCase(Locale.ROOT);
        String q = query == null || query.isBlank() ? null : "%" + query.trim().toLowerCase(Locale.ROOT) + "%";

        // One row per sale, with its tenders, refunds, debt and invoice folded in by sale id.
        List<Map<String, Object>> sales = jdbc.queryForList(
                "SELECT s.id, s.sale_date, s.sale_time, s.client_id, s.client_name, s.staff_id, st.name AS staff_name, "
                        + "  s.total, COALESCE(s.tip_amount, 0) AS tip, s.status, s.payment_method, s.bill_number, "
                        + "  (SELECT COALESCE(json_agg(json_build_object('method', p.method, 'amount', p.amount)), '[]') "
                        + "     FROM sale_payments p WHERE p.sale_id = s.id AND p.amount > 0) AS tenders, "
                        + "  (SELECT COALESCE(SUM(r.amount), 0) FROM sale_refunds r WHERE r.sale_id = s.id) AS refunded, "
                        + "  (SELECT COALESCE(SUM(CASE WHEN b.kind = 'DEBT' THEN b.amount ELSE -b.amount END), 0) "
                        + "     FROM client_balance_entries b WHERE b.business_id = s.business_id AND b.sale_id = s.id) AS owed, "
                        + "  (SELECT i.number FROM invoices i WHERE i.sale_id = s.id AND i.business_id = s.business_id "
                        + "     AND i.status = 'ISSUED' ORDER BY i.id DESC LIMIT 1) AS invoice_number, "
                        + "  (SELECT string_agg(si.service_name, ', ' ORDER BY si.id) FROM sale_items si WHERE si.sale_id = s.id) AS items "
                        + "FROM salon_sales s LEFT JOIN staff st ON st.id = s.staff_id AND st.business_id = s.business_id "
                        + "WHERE s.business_id = ? AND s.sale_date BETWEEN ? AND ? "
                        + "  AND (?::bigint IS NULL OR s.staff_id = ?::bigint) "
                        + "  AND (?::text IS NULL OR LOWER(COALESCE(s.client_name, '')) LIKE ?::text OR LOWER(COALESCE(s.bill_number, '')) LIKE ?::text) "
                        + "ORDER BY s.sale_date DESC, s.sale_time DESC, s.id DESC",
                businessId, start, end, staffId, staffId, q, q, q);

        List<Map<String, Object>> rows = new ArrayList<>();
        for (Map<String, Object> s : sales) {
            Map<String, Object> r = saleRow(s);
            if (keep(r, m, st)) rows.add(r);
        }
        // Online purchases that are not till sales: gift cards bought on the salon page, wallet top-ups.
        if (staffId == null) {
            for (Map<String, Object> o : jdbc.queryForList(
                    "SELECT 'GIFT_CARD_ONLINE' AS kind, g.public_id::text AS ref, g.paid_at, g.buyer_name AS client_name, "
                            + "  g.amount, 0::numeric AS refunded FROM gift_card_orders g "
                            + "WHERE g.business_id = ? AND g.status = 'PAID' AND g.paid_at >= ? AND g.paid_at < ? "
                            + "UNION ALL "
                            + "SELECT 'WALLET_TOPUP', w.public_id::text, w.paid_at, TRIM(COALESCE(c.first_name, '') || ' ' || COALESCE(c.last_name, '')), w.amount, w.refunded_amount "
                            + "FROM wallet_topups w LEFT JOIN clients c ON c.id = w.client_id "
                            + "WHERE w.business_id = ? AND w.status = 'PAID' AND w.paid_at >= ? AND w.paid_at < ?",
                    businessId, start.atStartOfDay(), end.plusDays(1).atStartOfDay(),
                    businessId, start.atStartOfDay(), end.plusDays(1).atStartOfDay())) {
                Map<String, Object> r = onlineRow(o);
                if (q != null && !String.valueOf(r.get("clientName")).toLowerCase(Locale.ROOT).contains(q.replace("%", ""))) continue;
                if (keep(r, m, st)) rows.add(r);
            }
            rows.sort((a, b) -> (b.get("date") + " " + b.get("time")).compareTo(a.get("date") + " " + a.get("time")));
        }

        // Totals over every matching row (not only the first MAX_ROWS).
        Map<String, double[]> byDay = new TreeMap<>();
        Map<String, Double> byMethod = new LinkedHashMap<>();
        double takings = 0, refunds = 0, owed = 0, tips = 0;
        int count = 0;
        for (Map<String, Object> r : rows) {
            if ("VOID".equals(r.get("status"))) continue;
            count++;
            double paid = num(r.get("paid"));
            double ref = num(r.get("refunded"));
            takings += paid;
            refunds += ref;
            owed += num(r.get("owed"));
            tips += num(r.get("tip"));
            double[] d = byDay.computeIfAbsent(String.valueOf(r.get("date")), k -> new double[3]);
            d[0] += paid;
            d[1] += ref;
            d[2] += 1;
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> tenders = (List<Map<String, Object>>) r.get("methods");
            for (Map<String, Object> tdr : tenders) byMethod.merge(String.valueOf(tdr.get("method")), num(tdr.get("amount")), Double::sum);
        }
        List<Map<String, Object>> days = new ArrayList<>();
        byDay.forEach((day, v) -> days.add(Map.of("date", day, "takings", r2(v[0]), "refunds", r2(v[1]), "net", r2(v[0] - v[1]), "count", (int) v[2])));
        Map<String, Object> methods = new LinkedHashMap<>();
        byMethod.forEach((k, v) -> methods.put(k, r2(v)));

        Map<String, Object> totals = new LinkedHashMap<>();
        totals.put("takings", r2(takings));
        totals.put("refunds", r2(refunds));
        totals.put("net", r2(takings - refunds));
        totals.put("owed", r2(owed));
        totals.put("tips", r2(tips));
        totals.put("count", count);
        totals.put("byMethod", methods);
        // FG-W5-02: what chair renters took in the same period. Not part of the salon's takings above.
        totals.put("renterRevenue", r2(num(jdbc.queryForObject(
                "SELECT COALESCE(SUM(s.total - COALESCE(s.tip_amount, 0)), 0) FROM renter_sales s "
                        + "WHERE s.business_id = ? AND s.sale_date BETWEEN ? AND ? "
                        + "AND s.status IN ('COMPLETED', 'REFUNDED', 'PARTIALLY_REFUNDED')",
                java.math.BigDecimal.class, businessId, start, end))));

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("period", Map.of("start", start.toString(), "end", end.toString()));
        out.put("totals", totals);
        out.put("days", days);
        out.put("rows", rows.size() > MAX_ROWS ? rows.subList(0, MAX_ROWS) : rows);
        out.put("truncated", rows.size() > MAX_ROWS);
        return out;
    }

    private static boolean keep(Map<String, Object> r, String method, String status) {
        if (status != null && !status.equals(r.get("status"))) return false;
        if (method == null) return true;
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> tenders = (List<Map<String, Object>>) r.get("methods");
        return tenders.stream().anyMatch(t -> method.equals(t.get("method")));
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> saleRow(Map<String, Object> s) {
        double total = num(s.get("total"));
        double refunded = num(s.get("refunded"));
        double owed = Math.max(0, num(s.get("owed")));
        List<Map<String, Object>> tenders = new ArrayList<>();
        Object raw = s.get("tenders");
        try {
            List<Map<String, Object>> parsed = JSON.readValue(
                    String.valueOf(raw), List.class);
            Map<String, Double> merged = new LinkedHashMap<>();
            for (Map<String, Object> p : parsed) merged.merge(String.valueOf(p.get("method")), num(p.get("amount")), Double::sum);
            merged.forEach((k, v) -> tenders.add(Map.of("method", k, "amount", r2(v))));
        } catch (Exception ignored) {
            // no tenders recorded
        }
        if (tenders.isEmpty() && total - owed > 0) {
            // Sales rung up before split tenders (V89) carry one method on the sale row.
            String pm = s.get("payment_method") == null ? "CASH" : String.valueOf(s.get("payment_method"));
            tenders.add(Map.of("method", "SPLIT".equals(pm) ? "CASH" : pm, "amount", r2(total - owed)));
        }
        if (owed > 0) tenders.add(Map.of("method", "DEBT", "amount", r2(owed)));
        double paid = tenders.stream().filter(t -> !"DEBT".equals(t.get("method"))).mapToDouble(t -> num(t.get("amount"))).sum();

        String status;
        String saleStatus = String.valueOf(s.get("status"));
        if ("CANCELLED".equals(saleStatus)) status = "VOID";
        else if (refunded > 0 && refunded >= paid - 0.005) status = "REFUNDED";
        else if (refunded > 0) status = "PART_REFUNDED";
        else if (owed > 0 && paid <= 0.005) status = "OWED";
        else if (owed > 0) status = "PARTIAL";
        else status = "PAID";

        Map<String, Object> r = new LinkedHashMap<>();
        r.put("id", s.get("id"));
        r.put("kind", "SALE");
        r.put("date", dateOf(s.get("sale_date")));
        r.put("time", s.get("sale_time") == null ? "" : String.valueOf(s.get("sale_time")).substring(0, 5));
        r.put("clientId", s.get("client_id"));
        r.put("clientName", s.get("client_name"));
        r.put("staffId", s.get("staff_id"));
        r.put("staffName", s.get("staff_name"));
        r.put("items", s.get("items"));
        r.put("total", r2(total));
        r.put("paid", r2(paid));
        r.put("tip", r2(num(s.get("tip"))));
        r.put("refunded", r2(refunded));
        r.put("owed", r2(owed));
        r.put("methods", tenders);
        r.put("status", status);
        r.put("billNumber", s.get("bill_number"));
        r.put("invoiceNumber", s.get("invoice_number"));
        return r;
    }

    private Map<String, Object> onlineRow(Map<String, Object> o) {
        java.sql.Timestamp ts = (java.sql.Timestamp) o.get("paid_at");
        double amount = num(o.get("amount"));
        double refunded = num(o.get("refunded"));
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("kind", o.get("kind"));
        r.put("ref", o.get("ref"));
        r.put("date", ts.toLocalDateTime().toLocalDate().toString());
        r.put("time", ts.toLocalDateTime().toLocalTime().toString().substring(0, 5));
        r.put("clientName", o.get("client_name"));
        r.put("items", null);
        r.put("total", r2(amount));
        r.put("paid", r2(amount));
        r.put("tip", 0.0);
        r.put("refunded", r2(refunded));
        r.put("owed", 0.0);
        r.put("methods", List.of(Map.of("method", "ONLINE", "amount", r2(amount))));
        r.put("status", refunded >= amount - 0.005 && refunded > 0 ? "REFUNDED" : refunded > 0 ? "PART_REFUNDED" : "PAID");
        return r;
    }

    private static String dateOf(Object d) {
        if (d instanceof Date sd) return sd.toLocalDate().toString();
        return String.valueOf(d).substring(0, 10);
    }

    private static double num(Object v) {
        if (v == null) return 0;
        if (v instanceof Number n) return n.doubleValue();
        try {
            return Double.parseDouble(v.toString());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static double r2(double v) {
        return BigDecimal.valueOf(v).setScale(2, RoundingMode.HALF_UP).doubleValue();
    }
}
