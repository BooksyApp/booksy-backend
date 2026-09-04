package com.booksy.booking.service;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * #238 / #242: refund a paid booking (and, when a sale is cancelled, reconcile it).
 *
 * <p>A refund issues the Stripe refund <em>first</em>; only if that succeeds (or Stripe
 * is disabled) does the booking flip to {@code REFUNDED}, a {@code refunds} row get
 * written, and the linked commissions get cancelled — so a provider failure never
 * leaves the books saying "refunded" when the money didn't move.
 */
@Service
public class RefundService {

    private final JdbcTemplate jdbc;
    private final PaymentService paymentService;

    public RefundService(JdbcTemplate jdbc, PaymentService paymentService) {
        this.jdbc = jdbc;
        this.paymentService = paymentService;
    }

    /**
     * Refund a booking that is currently {@code PAID}. {@code amount} null → full price.
     * Idempotent-ish: a booking already {@code REFUNDED} returns its existing refund.
     */
    @Transactional
    public Map<String, Object> refundBooking(long bookingId, BigDecimal amount, String reason) {
        Map<String, Object> appt;
        try {
            appt = jdbc.queryForMap(
                    "SELECT id, business_id, price, payment_status, stripe_payment_intent FROM appointments WHERE id = ?",
                    bookingId);
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Booking not found: " + bookingId);
        }

        String status = String.valueOf(appt.get("payment_status"));
        if ("REFUNDED".equals(status)) {
            List<Map<String, Object>> prior = jdbc.queryForList(
                    "SELECT id, amount, currency, stripe_refund_id, reason, status, created_at "
                    + "FROM refunds WHERE booking_id = ? ORDER BY id DESC LIMIT 1", bookingId);
            return prior.isEmpty() ? summary(bookingId, BigDecimal.ZERO, null, reason, "ALREADY_REFUNDED")
                    : prior.get(0);
        }
        if (!"PAID".equals(status)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Booking " + bookingId + " is not paid (payment_status=" + status + ")");
        }

        BigDecimal price = appt.get("price") instanceof BigDecimal p ? p : BigDecimal.ZERO;
        BigDecimal refundAmount = amount != null ? amount : price;
        Long businessId = appt.get("business_id") instanceof Number n ? n.longValue() : null;
        String intent = (String) appt.get("stripe_payment_intent");
        String currency = businessCurrency(businessId);

        String stripeRefundId = paymentService.refund(intent, amount, reason); // 502 if the provider fails

        jdbc.update("UPDATE appointments SET payment_status = 'REFUNDED', updated_at = NOW() WHERE id = ?", bookingId);
        jdbc.update(
                "INSERT INTO refunds (business_id, booking_id, amount, currency, stripe_refund_id, reason, status) "
                + "VALUES (?,?,?,?,?,?, 'COMPLETED')",
                businessId, bookingId, refundAmount, currency, stripeRefundId, reason);
        // #59/#264: a refunded visit earns no commission.
        jdbc.update("UPDATE commissions SET status = 'CANCELLED', updated_at = NOW() "
                + "WHERE appointment_id = ? AND status <> 'CANCELLED'", bookingId);

        return summary(bookingId, refundAmount, stripeRefundId, reason, "COMPLETED");
    }

    /**
     * #242: called by {@code SalesService.cancel} — if the cancelled sale's linked
     * appointment was paid, refund it. Silent no-op when there's nothing to refund.
     */
    @Transactional
    public void reconcileCancelledSale(Long appointmentId, String reason) {
        if (appointmentId == null) {
            return;
        }
        String status = jdbc.query(
                "SELECT payment_status FROM appointments WHERE id = ?",
                rs -> rs.next() ? rs.getString(1) : null, appointmentId);
        if ("PAID".equals(status)) {
            refundBooking(appointmentId, null, reason != null ? reason : "Sale cancelled");
        }
    }

    private String businessCurrency(Long businessId) {
        if (businessId == null) {
            return null;
        }
        try {
            return jdbc.queryForObject("SELECT currency FROM businesses WHERE id = ?", String.class, businessId);
        } catch (Exception e) {
            return null;
        }
    }

    private static Map<String, Object> summary(long bookingId, BigDecimal amount, String refundId,
                                               String reason, String status) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("bookingId", bookingId);
        m.put("amount", amount);
        m.put("stripeRefundId", refundId);
        m.put("reason", reason);
        m.put("status", status);
        return m;
    }
}
