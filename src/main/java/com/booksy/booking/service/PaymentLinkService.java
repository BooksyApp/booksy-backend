package com.booksy.booking.service;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/**
 * FG-W6-04: a payment link (and its QR) a salon sends so a customer can pay a booking from their
 * own phone. The link is an unguessable UUID; the amount is ALWAYS worked out here from the
 * booking row (price minus a deposit already paid) — the page and the client never send a number.
 * The customer pays on Stripe Checkout; the verified webhook settles the booking and closes the
 * link, so a link can never mark anything paid by itself.
 */
@Service
@Slf4j
public class PaymentLinkService {

    private static final int VALID_HOURS = 72;

    private final JdbcTemplate jdbc;
    private final PaymentService payments;
    private final String customerWebUrl;

    public PaymentLinkService(JdbcTemplate jdbc, PaymentService payments,
                              @Value("${app.customer-web-url:https://getbooqi.tech}") String customerWebUrl) {
        this.jdbc = jdbc;
        this.payments = payments;
        this.customerWebUrl = customerWebUrl.endsWith("/")
                ? customerWebUrl.substring(0, customerWebUrl.length() - 1) : customerWebUrl;
    }

    /** What is still owed on the booking, computed on the server. Zero or less means nothing to pay. */
    BigDecimal amountDue(Map<String, Object> appt) {
        BigDecimal price = appt.get("price") instanceof BigDecimal p ? p : BigDecimal.ZERO;
        BigDecimal deposit = Boolean.TRUE.equals(appt.get("deposit_paid")) && appt.get("deposit_amount") instanceof BigDecimal d
                ? d : BigDecimal.ZERO;
        return price.subtract(deposit).max(BigDecimal.ZERO).setScale(2, java.math.RoundingMode.HALF_UP);
    }

    /** Hub: make (or reuse the still-open) link for a booking of the caller's own salon. */
    public Map<String, Object> createForBooking(long bookingId) {
        if (!payments.isOnlineEnabled()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Online payments are not switched on");
        }
        Map<String, Object> appt = loadBooking(bookingId);
        requirePayable(appt);
        BigDecimal due = amountDue(appt);
        if (due.signum() <= 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Nothing is left to pay on this booking");
        }
        long businessId = ((Number) appt.get("business_id")).longValue();
        String currency = currencyOf(businessId);

        List<Map<String, Object>> open = jdbc.queryForList(
                "SELECT public_id, amount, expires_at FROM payment_links WHERE appointment_id = ? AND status = 'OPEN' "
                + "AND expires_at > NOW() ORDER BY id DESC LIMIT 1", bookingId);
        UUID id;
        java.sql.Timestamp expires;
        if (!open.isEmpty()) {
            id = (UUID) open.get(0).get("public_id");
            expires = (java.sql.Timestamp) open.get(0).get("expires_at");
            jdbc.update("UPDATE payment_links SET amount = ?, currency = ? WHERE public_id = ?", due, currency, id);
        } else {
            Map<String, Object> row = jdbc.queryForMap(
                    "INSERT INTO payment_links (business_id, appointment_id, amount, currency, expires_at) "
                    + "VALUES (?, ?, ?, ?, NOW() + (? * INTERVAL '1 hour')) RETURNING public_id, expires_at",
                    businessId, bookingId, due, currency, VALID_HOURS);
            id = (UUID) row.get("public_id");
            expires = (java.sql.Timestamp) row.get("expires_at");
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", id.toString());
        out.put("url", customerWebUrl + "/pay?t=" + id);
        out.put("amount", due);
        out.put("currency", currency);
        out.put("expiresAt", expires.toInstant().toString());
        out.put("status", "OPEN");
        return out;
    }

    /** Public: what the customer sees before paying. Unknown or expired ids look the same (404). */
    public Map<String, Object> describe(UUID id) {
        Map<String, Object> link = loadLink(id);
        long apptId = ((Number) link.get("appointment_id")).longValue();
        Map<String, Object> appt = loadBooking(apptId);
        Map<String, Object> out = new LinkedHashMap<>();
        boolean expired = ((java.sql.Timestamp) link.get("expires_at")).toInstant().isBefore(java.time.Instant.now());
        String status = String.valueOf(link.get("status"));
        if ("OPEN".equals(status) && expired) status = "EXPIRED";
        out.put("status", status);
        out.put("amount", "PAID".equals(status) ? link.get("amount") : amountDue(appt));
        out.put("currency", link.get("currency"));
        out.put("salonName", jdbc.queryForObject("SELECT name FROM businesses WHERE id = ?", String.class,
                ((Number) appt.get("business_id")).longValue()));
        out.put("serviceName", appt.get("service_name"));
        out.put("date", String.valueOf(appt.get("appointment_date")));
        out.put("time", String.valueOf(appt.get("start_time")));
        out.put("payable", "OPEN".equals(status) && isPayable(appt) && amountDue(appt).signum() > 0 && payments.isOnlineEnabled());
        return out;
    }

    /** Public: open Stripe Checkout for the link. The amount is recomputed here, not read from the link. */
    public Map<String, String> checkout(UUID id) {
        Map<String, Object> link = loadLink(id);
        if (!"OPEN".equals(link.get("status"))
                || ((java.sql.Timestamp) link.get("expires_at")).toInstant().isBefore(java.time.Instant.now())) {
            throw new ResponseStatusException(HttpStatus.GONE, "This payment link is no longer open");
        }
        if (!payments.isOnlineEnabled()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Online payments are not switched on");
        }
        long apptId = ((Number) link.get("appointment_id")).longValue();
        Map<String, Object> appt = loadBooking(apptId);
        requirePayable(appt);
        BigDecimal due = amountDue(appt);
        if (due.signum() <= 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Nothing is left to pay on this booking");
        }
        long businessId = ((Number) appt.get("business_id")).longValue();
        String currency = currencyOf(businessId);
        String page = customerWebUrl + "/pay?t=" + id;
        String url = payments.createCheckoutSession(apptId, businessId, due, currency.toLowerCase(),
                page + "&paid=1", page, (String) appt.get("client_email"), "paylink", null,
                Map.of("paymentLinkId", id.toString()));
        jdbc.update("UPDATE payment_links SET amount = ?, currency = ? WHERE public_id = ?", due, currency, id);
        return Map.of("checkoutUrl", url);
    }

    private Map<String, Object> loadLink(UUID id) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT appointment_id, amount, currency, status, expires_at FROM payment_links WHERE public_id = ?", id);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Payment link not found");
        return rows.get(0);
    }

    private Map<String, Object> loadBooking(long id) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT business_id, price, deposit_paid, deposit_amount, payment_status, status, client_email, "
                + "service_name, appointment_date, start_time FROM appointments WHERE id = ?", id);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Booking not found");
        return rows.get(0);
    }

    private static boolean isPayable(Map<String, Object> appt) {
        String ps = String.valueOf(appt.get("payment_status"));
        String st = String.valueOf(appt.get("status"));
        return !"PAID".equals(ps) && !"REFUNDED".equals(ps) && !"CANCELLED".equals(st) && !"NO_SHOW".equals(st);
    }

    private static void requirePayable(Map<String, Object> appt) {
        if (!isPayable(appt)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This booking can no longer be paid online");
        }
    }

    private String currencyOf(long businessId) {
        String c = jdbc.queryForObject("SELECT currency FROM businesses WHERE id = ?", String.class, businessId);
        return c == null || c.isBlank() ? "USD" : c.toUpperCase();
    }
}
