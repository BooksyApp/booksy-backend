package com.booksy.subscription.api;

import java.util.Map;

/**
 * Published surface of the subscription (salon billing) module for one-off purchases a salon makes
 * through Checkout. The payments webhook receives every Checkout event for the platform, so a paid
 * message pack is announced there and handed over here.
 */
public interface BillingPurchaseApi {

    /**
     * A salon-billing Checkout completed. Does nothing (returns false) for a payment type it does
     * not own. Idempotent: a redelivered event credits nothing twice. Never throws.
     *
     * @param paymentType metadata {@code paymentType}, for example {@code message_pack}
     * @return true when this module owns the payment type (handled or already handled)
     */
    boolean onCheckoutCompleted(String paymentType, Map<String, String> metadata, String sessionId, String paymentRef);

    /** A salon-billing Checkout expired or failed unpaid. Same contract as above. */
    boolean onCheckoutExpired(String paymentType, Map<String, String> metadata, String sessionId);
}
