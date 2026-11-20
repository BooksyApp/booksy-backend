package com.booksy.payment.api;

import java.math.BigDecimal;

/**
 * What booqi owes salons for money it collected itself (online card payments). Called from the
 * booking module on a webhook-confirmed payment and on every provider refund. Pay-at-salon money
 * never comes through here: the salon already holds it and booqi takes no commission.
 */
public interface SettlementApi {

    /**
     * Books a payable for a confirmed online payment: gross, commission at the salon's current
     * rate, net owed. Idempotent on {@code paymentRef}; a replay changes nothing.
     */
    void recordOnlinePayment(long businessId, Long saleId, String paymentIntent, String paymentRef, BigDecimal gross);

    /**
     * Offsets a provider refund of {@code paymentIntent} (null amount = whatever is left) with a
     * negative item and a proportional commission reversal. Idempotent on {@code refundRef}.
     * A no-op when the intent never produced a payable (a pay-at-salon sale, a shop order).
     */
    void recordOnlineRefund(String paymentIntent, BigDecimal amount, String refundRef);
}
