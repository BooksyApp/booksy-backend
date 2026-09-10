package com.booksy.payment;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import com.booksy.payment.api.StripeConnectApi;

/** {@link StripeConnectApi} over {@link StripeConnectService}. */
@Component
@Slf4j
public class StripeConnectApiImpl implements StripeConnectApi {

    private final StripeConnectService connect;

    public StripeConnectApiImpl(StripeConnectService connect) {
        this.connect = connect;
    }

    @Override
    public boolean applyAccountCapabilities(String stripeAccountId, boolean chargesEnabled, boolean payoutsEnabled) {
        try {
            return connect.applyCapabilities(stripeAccountId, chargesEnabled, payoutsEnabled);
        } catch (Exception e) {
            // Contract says never throw: the caller is a webhook, and a 500 there buys
            // three days of Stripe retries for a mirror that the panel refreshes anyway.
            log.warn("Could not apply capabilities for Stripe account {}: {}", stripeAccountId, e.getMessage());
            return false;
        }
    }
}
