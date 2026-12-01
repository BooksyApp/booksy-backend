package com.booksy.payment;

import java.util.Map;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The salon's "get paid" setup, for its own panel.
 *
 * <p>Mounted under {@code /api/businesses/{businessId}/…} for the same reason
 * {@link com.booksy.payment.money.MoneyController} is: that prefix is already scoped to
 * the caller's own salon by the tenant filter, so one salon cannot start onboarding — or
 * read the payout state — of another.
 */
@RestController
@RequestMapping("/api/businesses/{businessId}/stripe")
public class StripeConnectController {

    /** Admin switches (feature_flags) and the online-payment switch: closed = 403, shown as "Tezliklə". */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.booksy.platform.features.OnlinePaymentsGate onlinePayments;


    private void requireOnlinePayments() {
        if (onlinePayments == null || !onlinePayments.isLive()) {
            throw com.booksy.platform.features.OnlinePaymentsGate.disabled();
        }
    }

    private final StripeConnectService connect;

    public StripeConnectController(StripeConnectService connect) {
        this.connect = connect;
    }

    /** Whether this salon can be paid, and what the panel should offer if it cannot. */
    @GetMapping("/status")
    public Map<String, Object> status(@PathVariable long businessId) {
        return connect.status(businessId);
    }

    /**
     * Begin (or resume) Stripe's hosted onboarding.
     *
     * <p>POST rather than GET: it creates a Connect account the first time it is called,
     * and account creation is not something a prefetch or a crawler should be able to do.
     */
    @PostMapping("/onboarding")
    public Map<String, Object> onboarding(@PathVariable long businessId,
                                          @RequestBody(required = false) OnboardingRequest body) {
        requireOnlinePayments();
        String returnUrl = body == null ? null : body.returnUrl();
        String refreshUrl = body == null ? null : body.refreshUrl();
        return connect.onboardingLink(businessId, returnUrl, refreshUrl);
    }

    /**
     * Where the salon lands after Stripe. Pulls the account's state now rather than
     * waiting for {@code account.updated} — the salon is looking at the screen, and
     * "connected" appearing a minute later reads as the setup having failed.
     */
    @PostMapping("/refresh")
    public Map<String, Object> refresh(@PathVariable long businessId) {
        requireOnlinePayments();
        return connect.refresh(businessId);
    }

    /** Both URLs are allow-list checked before Stripe is given them. */
    public record OnboardingRequest(String returnUrl, String refreshUrl) {}
}
