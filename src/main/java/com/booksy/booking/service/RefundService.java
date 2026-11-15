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
        return refundBooking(bookingId, amount, reason, null);
    }

    /**
     * @param forcedSaleId the (cancelled) sale being unwound, when the refund comes from voiding a
     *     ticket; null means "the booking's completed sale, if any".
     */
    private Map<String, Object> refundBooking(long bookingId, BigDecimal amount, String reason, Long forcedSaleId) {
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
        Long businessId = appt.get("business_id") instanceof Number n ? n.longValue() : null;

        // What the customer actually paid for the visit — the till's sale, net of the tip
        // (the tip went to the stylist) — not the list price. Refunding the list price gave
        // back 50.00 on a visit paid 42.50 with a promo code.
        Map<String, Object> sale = forcedSaleId != null
                ? jdbc.queryForList(
                        "SELECT id, COALESCE(total, 0) - COALESCE(tip_amount, 0) AS paid, "
                        + "COALESCE(subtotal, 0) AS subtotal, drawer_session_id, payment_method, status "
                        + "FROM sales WHERE id = ?", forcedSaleId).stream().findFirst().orElse(null)
                : jdbc.queryForList(
                "SELECT id, COALESCE(total, 0) - COALESCE(tip_amount, 0) AS paid, COALESCE(subtotal, 0) AS subtotal, "
                + "drawer_session_id, payment_method, status "
                + "FROM sales WHERE appointment_id = ? AND status = 'COMPLETED' "
                // A visit ticket covers several bookings: its refund share is worked out below
                // from what each booking's lines were charged.
                + "ORDER BY id DESC LIMIT 1",
                bookingId).stream().findFirst().orElse(null);
        BigDecimal paid = price;
        if (sale != null && sale.get("paid") instanceof BigDecimal net) {
            long saleIdForShare = ((Number) sale.get("id")).longValue();
            BigDecimal subtotal = sale.get("subtotal") instanceof BigDecimal st ? st : BigDecimal.ZERO;
            paid = chargedShare(saleIdForShare, bookingId, net, subtotal);
            // Never more than the sale took in total, nor than this booking's share, counting
            // whatever has already gone back.
            BigDecimal onBooking = nz(jdbc.queryForObject(
                    "SELECT COALESCE(SUM(amount), 0) FROM refunds WHERE sale_id = ? AND booking_id = ? "
                    + "AND status = 'COMPLETED'", BigDecimal.class, saleIdForShare, bookingId));
            BigDecimal onSale = nz(jdbc.queryForObject(
                    "SELECT COALESCE(SUM(amount), 0) FROM refunds WHERE sale_id = ? AND status = 'COMPLETED'",
                    BigDecimal.class, saleIdForShare));
            paid = paid.subtract(onBooking).min(net.subtract(onSale)).max(BigDecimal.ZERO);
        }
        if (forcedSaleId != null && sale != null && amount == null && paid.signum() <= 0) {
            // Voiding a ticket that has nothing left to give back for this booking.
            jdbc.update("UPDATE appointments SET payment_status = 'REFUNDED', updated_at = NOW() WHERE id = ?", bookingId);
            jdbc.update("UPDATE commissions SET status = 'CANCELLED', updated_at = NOW() "
                    + "WHERE appointment_id = ? AND status <> 'CANCELLED'", bookingId);
            return summary(bookingId, BigDecimal.ZERO, null, reason, "NOTHING_TO_REFUND");
        }
        BigDecimal refundAmount = amount != null ? amount : paid;
        if (refundAmount.signum() <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A refund has to be more than zero");
        }
        if (refundAmount.compareTo(paid) > 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Only " + paid + " was paid for this booking — that is the most that can go back.");
        }
        String intent = (String) appt.get("stripe_payment_intent");
        String currency = businessCurrency(businessId);

        // Paid online: the provider sends it back. Paid at the salon: the salon hands it
        // back, so there is no provider refund to record — it used to be stamped with a
        // made-up "mock-refund-…" id as if the card had been credited.
        String stripeRefundId = intent == null || intent.isBlank()
                ? null
                : paymentService.refund(intent, amount, reason); // 502 if the provider fails

        jdbc.update("UPDATE appointments SET payment_status = 'REFUNDED', updated_at = NOW() WHERE id = ?", bookingId);
        Long saleId = sale == null ? null : ((Number) sale.get("id")).longValue();
        jdbc.update(
                "INSERT INTO refunds (business_id, booking_id, sale_id, amount, currency, stripe_refund_id, reason, status) "
                + "VALUES (?,?,?,?,?,?,?, 'COMPLETED')",
                businessId, bookingId, saleId, refundAmount, currency, stripeRefundId, reason);
        // #59/#264: a refunded visit earns no commission.
        jdbc.update("UPDATE commissions SET status = 'CANCELLED', updated_at = NOW() "
                + "WHERE appointment_id = ? AND status <> 'CANCELLED'", bookingId);
        if (saleId != null) {
            // A full refund unmakes the sale: revenue and analytics count COMPLETED sales
            // only, so it would otherwise stay in the takings. A voided (CANCELLED) ticket
            // stays cancelled, and a visit ticket is only refunded once all of it has gone back.
            BigDecimal saleNet = sale.get("paid") instanceof BigDecimal n ? n : BigDecimal.ZERO;
            BigDecimal refundedOnSale = nz(jdbc.queryForObject(
                    "SELECT COALESCE(SUM(amount), 0) FROM refunds WHERE sale_id = ? AND status = 'COMPLETED'",
                    BigDecimal.class, saleId));
            if ("COMPLETED".equals(String.valueOf(sale.get("status"))) && refundedOnSale.compareTo(saleNet) >= 0) {
                jdbc.update("UPDATE sales SET status = 'REFUNDED', updated_at = NOW() WHERE id = ?", saleId);
            }
            // Cash handed back comes out of the drawer if it is open, so the count balances.
            if (stripeRefundId == null && "CASH".equalsIgnoreCase(String.valueOf(sale.get("payment_method")))) {
                List<Long> open = jdbc.queryForList(
                        "SELECT id FROM cash_drawer_sessions WHERE business_id = ? AND status = 'OPEN' "
                        + "ORDER BY id DESC LIMIT 1", Long.class, businessId);
                if (!open.isEmpty()) {
                    jdbc.update("INSERT INTO cash_drawer_movements (session_id, business_id, direction, amount, reason) "
                            + "VALUES (?, ?, 'OUT', ?, ?)", open.get(0), businessId, refundAmount,
                            "Refund, booking #" + bookingId);
                }
            }
        }

        return summary(bookingId, refundAmount, stripeRefundId, reason, "COMPLETED");
    }

    /**
     * #242: called by {@code SalesService.cancel} — if the cancelled sale's linked
     * appointment was paid, refund it. Silent no-op when there's nothing to refund.
     */
    @Transactional
    public void reconcileCancelledSale(Long appointmentId, Long saleId, String reason) {
        if (appointmentId == null) {
            return;
        }
        String status = jdbc.query(
                "SELECT payment_status FROM appointments WHERE id = ?",
                rs -> rs.next() ? rs.getString(1) : null, appointmentId);
        if ("PAID".equals(status)) {
            refundBooking(appointmentId, null, reason != null ? reason : "Sale cancelled", saleId);
        }
    }

    /** What this booking's lines were charged on the sale, after the sale-level discount. */
    private BigDecimal chargedShare(long saleId, long bookingId, BigDecimal net, BigDecimal subtotal) {
        Integer linked = jdbc.queryForObject(
                "SELECT COUNT(*) FROM sale_appointments WHERE sale_id = ?", Integer.class, saleId);
        if (linked == null || linked <= 1) {
            return net;   // a ticket for one booking: everything charged (less tip) is this booking's
        }
        BigDecimal lines = nz(jdbc.queryForObject(
                "SELECT COALESCE(SUM(total_price), 0) FROM sale_items WHERE sale_id = ? AND appointment_id = ?",
                BigDecimal.class, saleId, bookingId));
        if (subtotal.signum() <= 0) {
            return BigDecimal.ZERO;
        }
        return net.multiply(lines).divide(subtotal, 2, java.math.RoundingMode.HALF_UP).min(net);
    }

    private static BigDecimal nz(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }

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

    private Map<String, Object> summary(long bookingId, BigDecimal amount, String refundId,
                                               String reason, String status) {
        Map<String, Object> m = new LinkedHashMap<>();
        List<java.util.UUID> pub = jdbc.queryForList(
                "SELECT public_id FROM appointments WHERE id = ?", java.util.UUID.class, bookingId);
        m.put("bookingId", pub.isEmpty() ? null : pub.get(0));
        m.put("amount", amount);
        m.put("stripeRefundId", refundId);
        m.put("reason", reason);
        m.put("status", status);
        return m;
    }
}
