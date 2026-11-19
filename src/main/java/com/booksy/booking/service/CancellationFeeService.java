package com.booksy.booking.service;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * FG-W6-02: collects the late-cancellation fee the salon's policy asks for, and settles the
 * deposit the way that policy implies.
 *
 * <p>Order of money: the fee is kept out of the deposit first (a partial Stripe refund returns
 * the rest of the deposit); whatever the deposit does not cover is charged to the customer's
 * saved card off-session. A free cancellation returns the whole deposit. Everything amount-wise
 * is read from the booking row and the salon's policy on the server, never from a request.
 *
 * <p>Never throws: cancelling is always allowed, so a Stripe failure here is logged and the fee
 * is left as {@code OWED} for the salon to collect by hand. Without Stripe keys nothing is
 * charged or refunded and a fee that applies is simply recorded as OWED, as before.
 */
@Service
@Slf4j
public class CancellationFeeService {

    private final JdbcTemplate jdbc;
    private final PaymentService payments;
    private final SavedCardService savedCards;

    public CancellationFeeService(JdbcTemplate jdbc, PaymentService payments, SavedCardService savedCards) {
        this.jdbc = jdbc;
        this.payments = payments;
        this.savedCards = savedCards;
    }

    /** @return what was collected for the fee (zero when nothing could be taken online) */
    public BigDecimal settle(long appointmentId, String customerEmail, BigDecimal fee) {
        BigDecimal feeDue = fee == null ? BigDecimal.ZERO : fee;
        try {
            return doSettle(appointmentId, customerEmail, feeDue);
        } catch (Exception e) {
            log.error("Cancellation fee settlement for booking {} failed — left for the salon: {}",
                    appointmentId, e.toString());
            if (feeDue.signum() > 0) mark(appointmentId, "OWED", BigDecimal.ZERO, null);
            return BigDecimal.ZERO;
        }
    }

    private BigDecimal doSettle(long id, String email, BigDecimal fee) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT business_id, deposit_paid, deposit_amount, payment_status, stripe_payment_intent "
                + "FROM appointments WHERE id = ?", id);
        if (rows.isEmpty()) return BigDecimal.ZERO;
        Map<String, Object> a = rows.get(0);
        long businessId = ((Number) a.get("business_id")).longValue();
        boolean stripeOn = payments.isStripeEnabled();
        boolean paidInFull = "PAID".equals(a.get("payment_status"));
        BigDecimal deposit = Boolean.TRUE.equals(a.get("deposit_paid")) && a.get("deposit_amount") instanceof BigDecimal d
                ? d : BigDecimal.ZERO;
        String intent = (String) a.get("stripe_payment_intent");

        if (!stripeOn || paidInFull) {
            // A booking paid in full is refunded by the salon from the till (it chooses how much);
            // with Stripe off there is nothing to move. The fee, if any, is just recorded.
            if (fee.signum() > 0) mark(id, "OWED", BigDecimal.ZERO, null);
            return BigDecimal.ZERO;
        }

        BigDecimal retained = deposit.min(fee);
        if (deposit.signum() > 0 && intent != null && !intent.isBlank()) {
            BigDecimal toRefund = deposit.subtract(retained);
            if (toRefund.signum() > 0) {
                String refundId = payments.refund(intent, toRefund,
                        fee.signum() > 0 ? "Late cancellation: deposit minus fee" : "Cancelled in time: deposit returned",
                        "cancel-refund-" + id);
                jdbc.update("INSERT INTO refunds (business_id, booking_id, amount, currency, stripe_refund_id, reason, status) "
                        + "VALUES (?, ?, ?, (SELECT currency FROM businesses WHERE id = ?), ?, ?, 'COMPLETED')",
                        businessId, id, toRefund, businessId, refundId, "Cancellation policy");
            }
        } else {
            retained = BigDecimal.ZERO;   // no deposit to keep it from
        }

        BigDecimal collected = retained;
        String intentOfFee = null;
        BigDecimal remaining = fee.subtract(retained);
        if (remaining.signum() > 0 && email != null && savedCards.hasSavedCard(email)) {
            Map<String, Object> res = savedCards.chargeSaved(email, id, remaining, null,
                    "Cancellation fee", "cancel-fee-" + id);
            if (Boolean.TRUE.equals(res.get("paid"))) {
                collected = collected.add(remaining);
                intentOfFee = String.valueOf(res.get("paymentIntentId"));
            }
        }
        if (fee.signum() > 0) {
            mark(id, collected.compareTo(fee) >= 0 ? (retained.compareTo(fee) >= 0 ? "RETAINED" : "CHARGED") : "OWED",
                    collected, intentOfFee);
        }
        return collected;
    }

    private void mark(long id, String status, BigDecimal collected, String intent) {
        jdbc.update("UPDATE appointments SET cancellation_fee_status = ?, cancellation_fee_collected = ?, "
                + "cancellation_fee_intent = ? WHERE id = ?", status, collected, intent, id);
    }
}
