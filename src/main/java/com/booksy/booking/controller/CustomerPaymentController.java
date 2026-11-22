package com.booksy.booking.controller;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.util.HtmlUtils;

/**
 * The customer's own payment history and receipts. Only sales that belong to the caller's email
 * (on the booking or on the sale) are ever read; any other id is a plain 404. A receipt shows what
 * the customer paid the salon: no platform fee or wallet wording.
 */
@RestController
@RequiredArgsConstructor
public class CustomerPaymentController {

    private static final int PAGE = 20;
    private static final String MINE = "(LOWER(a.client_email) = LOWER(?) OR LOWER(s.client_email) = LOWER(?))";
    private static final String FROM = "FROM sales s LEFT JOIN appointments a ON a.id = s.appointment_id "
            + "JOIN businesses b ON b.id = s.business_id WHERE s.status = 'COMPLETED' AND " + MINE;

    private final JdbcTemplate jdbc;

    @GetMapping("/api/customer/payments")
    public Map<String, Object> list(Authentication auth, @RequestParam(defaultValue = "0") int page) {
        String email = email(auth);
        int offset = Math.max(0, page) * PAGE;
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT s.id, s.public_id, a.public_id AS booking_id, b.name AS salon, b.currency, s.total, "
                        + "s.payment_method, s.sale_date, s.sale_time, "
                        + "(SELECT string_agg(i.service_name, ', ' ORDER BY i.id) FROM sale_items i WHERE i.sale_id = s.id) AS services, "
                        + "(SELECT string_agg(DISTINCT p.method, ',') FROM sale_payments p WHERE p.sale_id = s.id) AS methods "
                        + FROM + " ORDER BY s.sale_date DESC, s.sale_time DESC, s.id DESC LIMIT ? OFFSET ?",
                email, email, PAGE + 1, offset);
        boolean more = rows.size() > PAGE;
        List<Map<String, Object>> items = new ArrayList<>();
        for (Map<String, Object> r : rows.subList(0, Math.min(PAGE, rows.size()))) {
            Map<String, Object> o = new LinkedHashMap<>();
            String ref = String.valueOf(r.get("public_id"));
            o.put("id", ref);
            o.put("bookingId", r.get("booking_id") == null ? null : String.valueOf(r.get("booking_id")));
            o.put("salonName", r.get("salon"));
            o.put("serviceName", r.get("services"));
            o.put("amount", r.get("total"));
            o.put("currency", r.get("currency"));
            o.put("method", method(String.valueOf(r.get("methods")), String.valueOf(r.get("payment_method"))));
            o.put("paidAt", r.get("sale_date") + "T" + r.get("sale_time"));
            o.put("receiptUrl", "/api/customer/payments/" + ref + "/receipt");
            items.add(o);
        }
        return Map.of("items", items, "hasMore", more);
    }

    @GetMapping(value = "/api/customer/payments/{id}/receipt", produces = MediaType.TEXT_HTML_VALUE)
    public ResponseEntity<String> receipt(Authentication auth, @PathVariable String id) {
        String email = email(auth);
        UUID ref;
        try {
            ref = UUID.fromString(id);
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT s.id, b.name AS salon, b.address, b.currency, b.receipt_footer, s.subtotal, s.discount_amount, "
                        + "s.tip_amount, s.total, s.payment_method, s.sale_date, s.sale_time, "
                        + "(SELECT string_agg(DISTINCT p.method, ',') FROM sale_payments p WHERE p.sale_id = s.id) AS methods "
                        + FROM + " AND s.public_id = ?", email, email, ref);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        Map<String, Object> s = rows.get(0);
        String cur = esc(s.get("currency"));
        StringBuilder lines = new StringBuilder();
        for (Map<String, Object> i : jdbc.queryForList(
                "SELECT service_name, quantity, total_price FROM sale_items WHERE sale_id = ? ORDER BY id", s.get("id"))) {
            lines.append("<tr><td>").append(esc(i.get("service_name"))).append(" x").append(i.get("quantity") == null ? 1 : i.get("quantity"))
                    .append("</td><td class=r>").append(money(i.get("total_price"))).append(' ').append(cur).append("</td></tr>");
        }
        String html = "<!doctype html><html lang=\"az\"><head><meta charset=\"utf-8\"><title>Qəbz</title>"
                + "<style>body{font:15px system-ui,sans-serif;max-width:420px;margin:32px auto;padding:0 16px;color:#1c1917}"
                + "h1{font-size:20px;margin:0}table{width:100%;border-collapse:collapse;margin:16px 0}td{padding:6px 0}"
                + ".r{text-align:right}.t td{border-top:1px solid #d6d3d1;font-weight:600}.m{color:#78716c;font-size:13px}</style></head><body>"
                + "<h1>" + esc(s.get("salon")) + "</h1><div class=m>" + esc(s.get("address")) + "</div>"
                + "<p class=m>" + esc(s.get("sale_date")) + " " + esc(String.valueOf(s.get("sale_time")).substring(0, 5)) + "</p>"
                + "<table>" + lines
                + (positive(s.get("discount_amount")) ? "<tr><td>Endirim</td><td class=r>-" + money(s.get("discount_amount")) + ' ' + cur + "</td></tr>" : "")
                + (positive(s.get("tip_amount")) ? "<tr><td>Bəxşiş</td><td class=r>" + money(s.get("tip_amount")) + ' ' + cur + "</td></tr>" : "")
                + "<tr class=t><td>Cəmi</td><td class=r>" + money(s.get("total")) + ' ' + cur + "</td></tr></table>"
                + "<p class=m>" + esc(methodLabel(method(String.valueOf(s.get("methods")), String.valueOf(s.get("payment_method"))))) + "</p>"
                + (s.get("receipt_footer") == null ? "" : "<p class=m>" + esc(s.get("receipt_footer")) + "</p>")
                + "</body></html>";
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "inline; filename=\"receipt.html\"")
                .header("X-Content-Type-Options", "nosniff")
                .header(HttpHeaders.CACHE_CONTROL, "private, no-store")
                .contentType(MediaType.TEXT_HTML)
                .body(html);
    }

    static String method(String methods, String legacy) {
        if (methods != null && methods.contains("GIFT_CARD")) return "GIFT_CARD";
        if (methods != null && methods.contains("POINTS")) return "POINTS";
        if (legacy != null && (legacy.equals("CARD_DEPOSIT") || legacy.equals("ONLINE") || legacy.equals("STRIPE"))) return "CARD_DEPOSIT";
        return "SALON";
    }

    private static String methodLabel(String m) {
        return switch (m) {
            case "GIFT_CARD" -> "Hədiyyə kartı ilə ödənilib";
            case "POINTS" -> "Xallarla ödənilib";
            case "CARD_DEPOSIT" -> "Kartla ödənilib";
            default -> "Salonda ödənilib";
        };
    }

    private static boolean positive(Object o) {
        return o instanceof BigDecimal b && b.signum() > 0;
    }

    private static String money(Object o) {
        return o instanceof BigDecimal b ? b.setScale(2, java.math.RoundingMode.HALF_UP).toPlainString() : "0.00";
    }

    private static String esc(Object o) {
        return o == null ? "" : HtmlUtils.htmlEscape(String.valueOf(o));
    }

    private static String email(Authentication auth) {
        if (auth == null || auth.getName() == null) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        return auth.getName();
    }
}
