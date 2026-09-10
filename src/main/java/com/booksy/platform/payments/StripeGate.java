package com.booksy.platform.payments;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

/**
 * One answer to "is there a real payment provider behind this?", in the shared kernel so
 * every module can ask without reaching into another module's services.
 *
 * <p>{@code booking.PaymentService} has owned this answer since Stripe was only ever used
 * from the booking flow. Connect and the platform fee are not booking's business, and the
 * module rule (a module talks to another only through its {@code api/} package) makes
 * borrowing it impossible. The configuration is the honest place for it: both modules are
 * asking the same question of the same two properties.
 *
 * <p>Reads configuration only — it never contacts Stripe. A gate that made a network call
 * to answer would turn a provider outage into a failure to start.
 */
@Component
public class StripeGate {

    private final String secretKey;
    private final boolean enabled;

    public StripeGate(@Value("${stripe.secret-key:}") String secretKey,
                      @Value("${stripe.enabled:false}") boolean enabled) {
        this.secretKey = secretKey == null ? "" : secretKey;
        this.enabled = enabled;
    }

    /**
     * Configured <em>and</em> switched on. The key check is not redundant: a deployment
     * that sets {@code STRIPE_ENABLED=true} and forgets the key is the common mistake,
     * and it must read as "off", not fail on the first charge.
     */
    public boolean isStripeEnabled() {
        return enabled && !secretKey.isBlank();
    }

    /**
     * For endpoints that cannot do anything useful without Stripe.
     *
     * <p>503, not 500: nothing is broken, the feature is simply not configured in this
     * environment, and a salon panel should say "payments are not set up" rather than
     * show an error.
     */
    public void requireStripe() {
        if (!isStripeEnabled()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Payments are not configured");
        }
    }
}
