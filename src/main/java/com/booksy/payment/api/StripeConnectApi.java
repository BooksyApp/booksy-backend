package com.booksy.payment.api;

/**
 * Published surface of the payment module for a salon's Stripe Connect account (#106).
 *
 * <p>Exists for one caller: the booking module's webhook handler, which is where every
 * Stripe event already arrives and where {@code account.updated} therefore lands too.
 * Splitting the webhook endpoint in two so each module could own its own events would
 * mean registering two URLs with Stripe and verifying two signatures to save one
 * interface.
 */
public interface StripeConnectApi {

    /**
     * Mirror a Connect account's capabilities after Stripe reports they changed.
     *
     * <p>Takes the flags rather than a Stripe object so the booking module never has to
     * deserialize one — its webhook reads raw JSON, and this keeps it that way.
     *
     * <p>Never throws, and silently ignores an account this platform does not know:
     * a webhook that 500s is a webhook Stripe retries for three days.
     *
     * @return true when a salon row was actually updated
     */
    boolean applyAccountCapabilities(String stripeAccountId, boolean chargesEnabled, boolean payoutsEnabled);
}
