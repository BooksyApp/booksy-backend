package com.booksy.platform.features;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import com.booksy.platform.payments.StripeGate;
import com.booksy.platform.web.CodedStatusException;

/**
 * The one answer to "can a card be charged right now?" for every module.
 *
 * <p>Same rule as {@code onlinePayments} in GET /api/public/platform: the deploy switch
 * {@code app.online-payments.enabled} AND a configured Stripe. Every salon-side endpoint
 * that would open a card payment (promotion, paid plan, message pack, Connect onboarding,
 * payment link…) calls {@link #require()} first, so a closed switch is a clean 403 the
 * clients show as "Tezliklə" rather than an error from deep inside Stripe.
 */
@Component
public class OnlinePaymentsGate {

    public static final String ONLINE_PAYMENT_DISABLED = "ONLINE_PAYMENT_DISABLED";

    private final StripeGate stripe;
    private final boolean deploySwitch;

    public OnlinePaymentsGate(StripeGate stripe,
                              @Value("${app.online-payments.enabled:false}") boolean deploySwitch) {
        this.stripe = stripe;
        this.deploySwitch = deploySwitch;
    }

    public boolean isLive() {
        return deploySwitch && stripe.isStripeEnabled();
    }

    /** 403 + {@code ONLINE_PAYMENT_DISABLED} while online payment is off. */
    public void require() {
        if (!isLive()) throw disabled();
    }

    public static CodedStatusException disabled() {
        return new CodedStatusException(HttpStatus.FORBIDDEN, "Onlayn ödəniş hələ aktiv deyil", ONLINE_PAYMENT_DISABLED);
    }
}
