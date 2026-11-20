package com.booksy.payment.wallet;

import java.math.BigDecimal;

/**
 * Where top-up money comes from. Stripe (test mode) today; a licensed Azerbaijani PSP replaces it
 * by providing another bean of this type, with no change to the ledger, the till or the apps.
 */
public interface WalletTopupProvider {

    record Request(String topupRef, BigDecimal amount, String currency, String customerEmail,
                   String successUrl, String cancelUrl) {}

    /** {@code providerRef} identifies the payment at the provider; {@code url} is where the customer pays. */
    record Started(String providerRef, String url) {}

    String name();

    Started start(Request request);
}
