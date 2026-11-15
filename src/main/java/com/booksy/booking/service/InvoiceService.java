package com.booksy.booking.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.util.MoneyUtils;

/**
 * #294: structured invoices for a completed sale. Reads the {@code sales} /
 * {@code sale_items} rows plus the business block ({@code name}, {@code address},
 * {@code phone}, {@code currency}, {@code tax_rate} — currency/tax_rate added in
 * V17) and returns a JSON payload a frontend or a PDF renderer can lay out.
 *
 * <p>The stored {@code sales.total} stays the authoritative amount; the {@code tax}
 * line is computed from the business's <em>current</em> {@code tax_rate} against the
 * discounted subtotal and shown for transparency (a sale recorded before a tax rate
 * existed will show {@code tax = 0}).
 *
 * <p>This renders a receipt for a sale. It is not the numbered, stored document a
 * business customer expenses — that is {@code payment.money.IssuedInvoiceService}, which
 * freezes a snapshot and burns a number from a gapless per-year sequence.
 */
@Service
public class InvoiceService {

    private final JdbcTemplate jdbc;

    public InvoiceService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** The invoice for one sale, or 404 if there is no such sale. */
    public Map<String, Object> forSale(long saleId) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT s.id, s.business_id, s.client_name, s.client_email, s.client_phone, "
                + "s.sale_date, s.sale_time, s.subtotal, s.discount_amount, s.tip_amount, s.total, "
                + "s.payment_method, s.status, s.bill_number, s.created_at, "
                + "si.id AS item_id, si.service_name, si.service_type, si.quantity, si.unit_price, si.total_price "
                + "FROM sales s LEFT JOIN sale_items si ON si.sale_id = s.id WHERE s.id = ?", saleId);
        if (rows.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Sale not found: " + saleId);
        }
        return build(rows);
    }

    /** Every invoice for a business, newest first, optionally bounded by sale date. */
    public List<Map<String, Object>> forBusiness(long businessId, LocalDate from, LocalDate to) {
        StringBuilder sql = new StringBuilder(
                "SELECT s.id, s.business_id, s.client_name, s.client_email, s.client_phone, "
                + "s.sale_date, s.sale_time, s.subtotal, s.discount_amount, s.tip_amount, s.total, "
                + "s.payment_method, s.status, s.bill_number, s.created_at, "
                + "si.id AS item_id, si.service_name, si.service_type, si.quantity, si.unit_price, si.total_price "
                + "FROM sales s LEFT JOIN sale_items si ON si.sale_id = s.id WHERE s.business_id = ?");
        List<Object> args = new ArrayList<>();
        args.add(businessId);
        if (from != null) {
            sql.append(" AND s.sale_date >= ?");
            args.add(from);
        }
        if (to != null) {
            sql.append(" AND s.sale_date <= ?");
            args.add(to);
        }
        sql.append(" ORDER BY s.sale_date DESC, s.sale_time DESC, s.id DESC");

        List<Map<String, Object>> flat = jdbc.queryForList(sql.toString(), args.toArray());
        // group the LEFT JOIN rows by sale id, preserving order
        Map<Object, List<Map<String, Object>>> bySale = new LinkedHashMap<>();
        for (Map<String, Object> r : flat) {
            bySale.computeIfAbsent(r.get("id"), k -> new ArrayList<>()).add(r);
        }
        List<Map<String, Object>> out = new ArrayList<>(bySale.size());
        for (List<Map<String, Object>> saleRows : bySale.values()) {
            out.add(build(saleRows));
        }
        return out;
    }

    private Map<String, Object> build(List<Map<String, Object>> rows) {
        Map<String, Object> s = rows.get(0);
        long saleId = ((Number) s.get("id")).longValue();
        long businessId = ((Number) s.get("business_id")).longValue();

        Map<String, Object> biz = businessBlock(businessId);
        String currency = String.valueOf(biz.getOrDefault("currency", "USD"));
        BigDecimal taxRate = biz.get("taxRate") instanceof BigDecimal tr ? tr : BigDecimal.ZERO;

        BigDecimal subtotal = money(s.get("subtotal"));
        BigDecimal discount = money(s.get("discount_amount"));
        BigDecimal tip = money(s.get("tip_amount"));
        BigDecimal total = money(s.get("total"));
        BigDecimal taxable = subtotal.subtract(discount).max(BigDecimal.ZERO);
        // tax_rate is a PERCENT since V104 — it was a fraction before, and this line
        // multiplied by it directly. Left as it was, a 23% rate would bill 23x the sale.
        BigDecimal tax = taxable.multiply(taxRate)
                .divide(new BigDecimal("100"), MoneyUtils.SCALE, RoundingMode.HALF_UP);

        List<Map<String, Object>> lineItems = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            if (r.get("item_id") == null) {
                continue;
            }
            Map<String, Object> li = new LinkedHashMap<>();
            li.put("description", r.getOrDefault("service_name", "Service"));
            li.put("type", r.getOrDefault("service_type", "SERVICE"));
            li.put("quantity", r.getOrDefault("quantity", 1));
            li.put("unitPrice", money(r.get("unit_price")));
            li.put("lineTotal", money(r.get("total_price")));
            lineItems.add(li);
        }

        Map<String, Object> inv = new LinkedHashMap<>();
        inv.put("invoiceNumber", s.get("bill_number") != null && !String.valueOf(s.get("bill_number")).isBlank()
                ? s.get("bill_number") : "INV-" + businessId + "-" + saleId);
        inv.put("saleId", saleId);
        inv.put("issuedAt", String.valueOf(s.get("created_at")));
        inv.put("saleDate", String.valueOf(s.get("sale_date")));
        inv.put("currency", currency);
        inv.put("status", s.getOrDefault("status", "COMPLETED"));
        inv.put("paymentMethod", s.getOrDefault("payment_method", "CASH"));
        inv.put("business", biz);
        Map<String, Object> client = new LinkedHashMap<>();
        client.put("name", s.get("client_name"));
        client.put("email", s.get("client_email"));
        client.put("phone", s.get("client_phone"));
        inv.put("client", client);
        inv.put("lineItems", lineItems);
        inv.put("subtotal", subtotal);
        inv.put("discount", discount);
        inv.put("taxRate", taxRate);
        inv.put("tax", tax);
        inv.put("tip", tip);
        inv.put("total", total);
        return inv;
    }

    private Map<String, Object> businessBlock(long businessId) {
        try {
            Map<String, Object> row = jdbc.queryForMap(
                    "SELECT id, name, address, phone, currency, tax_rate, receipt_footer, brand_color FROM businesses WHERE id = ?", businessId);
            Map<String, Object> b = new LinkedHashMap<>();
            b.put("id", row.get("id"));
            b.put("name", row.get("name"));
            b.put("address", row.get("address"));
            b.put("phone", row.get("phone"));
            b.put("currency", row.get("currency") != null ? row.get("currency") : "USD");
            b.put("taxRate", row.get("tax_rate") != null ? row.get("tax_rate") : BigDecimal.ZERO);
            // Branding: printed under the receipt, and the accent it is drawn in.
            b.put("receiptFooter", row.get("receipt_footer"));
            b.put("brandColor", row.get("brand_color"));
            return b;
        } catch (Exception e) {
            Map<String, Object> b = new LinkedHashMap<>();
            b.put("id", businessId);
            b.put("currency", "USD");
            b.put("taxRate", BigDecimal.ZERO);
            return b;
        }
    }

    private static BigDecimal money(Object v) {
        if (v instanceof BigDecimal bd) {
            return bd;
        }
        if (v instanceof Number n) {
            return new BigDecimal(n.toString());
        }
        return BigDecimal.ZERO;
    }
}
