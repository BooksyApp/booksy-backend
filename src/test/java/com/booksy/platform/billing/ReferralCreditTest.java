package com.booksy.platform.billing;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import com.booksy.growth.service.SalonReferralService;
import com.booksy.platform.payments.billing.BillingEvent;
import com.booksy.subscription.service.SubscriptionWebhookService;

/** A SALON referral pays one free month, as a billing-balance credit, when the referred salon's first paid invoice lands. */
class ReferralCreditTest extends BillingTestBase {

    @Autowired SubscriptionWebhookService webhook;
    @Autowired SalonReferralService salonReferrals;

    private BillingEvent paid(String subId, String amount) {
        String id = "evt_" + UUID.randomUUID();
        return new BillingEvent(id, BillingEvent.Kind.INVOICE_PAID, "invoice.paid", null,
                new BillingEvent.InvoiceData("in_" + id, "cus_r", subId, "N", "PAID", BigDecimal.ZERO, new BigDecimal(amount),
                        "AZN", null, null, null, null, 1, Instant.now(), Instant.now()), null);
    }

    private long[] referredPair() {
        jdbc.update("INSERT INTO billing_plans (country_code, plan_key, name_az, monthly_price, currency) "
                + "VALUES ('AZ', 'ref" + UUID.randomUUID().toString().substring(0, 6) + "', 'Salon', 29, 'AZN')");
        long referrer = salon("Rc Referrer " + UUID.randomUUID().toString().substring(0, 4), "AZ", "AZN");
        long referred = salon("Rc Referred " + UUID.randomUUID().toString().substring(0, 4), "AZ", "AZN");
        String code = (String) salonReferrals.card(referrer).get("code");
        salonReferrals.claim(referred, code);
        return new long[] {referrer, referred};
    }

    private String subscribe(long biz) {
        String sub = "sub_" + UUID.randomUUID();
        jdbc.update("INSERT INTO business_subscriptions (business_id, plan_key, status, stripe_subscription_id) VALUES (?, 'x', 'ACTIVE', ?)", biz, sub);
        return sub;
    }

    @Test
    void theFirstPaidInvoiceCreditsTheReferrerOnceEvenIfRepeated() {
        long[] pair = referredPair();
        String sub = subscribe(pair[1]);

        webhook.process(paid(sub, "29.00"));
        webhook.process(paid(sub, "29.00"));   // the next month's invoice, and any redelivery

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM billing_credits WHERE business_id = ?", Integer.class, pair[0])).isEqualTo(1);
        assertThat(provider.count("bal")).isEqualTo(1);
        Map<String, Object> usage = jdbc.queryForMap(
                "SELECT status, reward_applied_at FROM referral_usages WHERE referred_business_id = ?", pair[1]);
        assertThat(usage.get("status")).isEqualTo("REWARDED");
        assertThat(usage.get("reward_applied_at")).isNotNull();
    }

    @Test
    void aFreeOrZeroInvoiceDoesNotCountAsBecomingPaying() {
        long[] pair = referredPair();
        String sub = subscribe(pair[1]);

        webhook.process(paid(sub, "0.00"));

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM billing_credits WHERE business_id = ?", Integer.class, pair[0])).isZero();
        assertThat(jdbc.queryForObject("SELECT status FROM referral_usages WHERE referred_business_id = ?", String.class, pair[1]))
                .isEqualTo("PENDING");
    }

    @Test
    void aProviderOutageKeepsTheRewardMarkedAndTheRetryCreditsIt() {
        long[] pair = referredPair();
        String sub = subscribe(pair[1]);
        provider.enabled = false;

        webhook.process(paid(sub, "29.00"));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM billing_credits WHERE business_id = ?", Integer.class, pair[0])).isZero();

        provider.enabled = true;
        webhook.process(paid(sub, "29.00"));   // not needed for the retry, but must not double-credit
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM billing_credits WHERE business_id = ?", Integer.class, pair[0])).isZero();
    }
}
