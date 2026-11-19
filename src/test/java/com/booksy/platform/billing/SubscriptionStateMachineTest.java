package com.booksy.platform.billing;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import com.booksy.platform.payments.billing.BillingEvent;
import com.booksy.platform.payments.billing.BillingEvent.Kind;
import com.booksy.subscription.service.BillingPlanService;
import com.booksy.subscription.service.SubscriptionWebhookService;

/** The subscription webhook state machine, including dunning, idempotency and out-of-order events. */
class SubscriptionStateMachineTest extends BillingTestBase {

    @Autowired SubscriptionWebhookService webhook;
    @Autowired BillingPlanService plans;

    private static BillingEvent.SubscriptionData sub(String subId, String status, long businessId, String priceId, boolean cancelAtEnd) {
        return new BillingEvent.SubscriptionData(subId, "cus_" + businessId, priceId, status,
                Instant.now().plusSeconds(86400L * 30), null, cancelAtEnd,
                Map.of("businessId", String.valueOf(businessId)));
    }

    private static BillingEvent subEvent(String eventId, Kind kind, BillingEvent.SubscriptionData d) {
        return new BillingEvent(eventId, kind, "customer.subscription.updated", d, null, null);
    }

    private static BillingEvent invoiceEvent(String eventId, Kind kind, String subId) {
        return new BillingEvent(eventId, kind, "invoice.x", null,
                new BillingEvent.InvoiceData("in_" + eventId, "cus_x", subId, "N-1", "OPEN", new BigDecimal("29.00"),
                        BigDecimal.ZERO, "EUR", null, null, "https://i.test", null, 1, Instant.now(), null), null);
    }

    private Map<String, Object> row(long businessId) {
        return jdbc.queryForMap("SELECT * FROM business_subscriptions WHERE business_id = ?", businessId);
    }

    private String evt() {
        return "evt_" + UUID.randomUUID();
    }

    @Test
    void trialThenActiveThenFailedPaymentThenRecovered() {
        long biz = salon("Sm One", "AZ", "AZN");
        String subId = "sub_" + UUID.randomUUID();

        webhook.process(subEvent(evt(), Kind.SUBSCRIPTION_UPSERT, sub(subId, "TRIALING", biz, null, false)));
        assertThat(row(biz).get("status")).isEqualTo("TRIALING");

        webhook.process(subEvent(evt(), Kind.SUBSCRIPTION_UPSERT, sub(subId, "ACTIVE", biz, null, false)));
        assertThat(row(biz).get("status")).isEqualTo("ACTIVE");

        webhook.process(invoiceEvent(evt(), Kind.INVOICE_PAYMENT_FAILED, subId));
        Map<String, Object> pastDue = row(biz);
        assertThat(pastDue.get("status")).isEqualTo("PAST_DUE");
        assertThat(pastDue.get("grace_until")).isNotNull();
        Object firstGrace = pastDue.get("grace_until");

        // A second failed retry must not push the grace deadline out.
        webhook.process(invoiceEvent(evt(), Kind.INVOICE_PAYMENT_FAILED, subId));
        assertThat(row(biz).get("grace_until")).isEqualTo(firstGrace);

        webhook.process(invoiceEvent(evt(), Kind.INVOICE_PAID, subId));
        Map<String, Object> recovered = row(biz);
        assertThat(recovered.get("status")).isEqualTo("ACTIVE");
        assertThat(recovered.get("grace_until")).isNull();
        assertThat(recovered.get("past_due_since")).isNull();
    }

    @Test
    void graceDaysComeFromTheAdminSetting() {
        jdbc.update("UPDATE platform_settings SET value = '3' WHERE key = 'billing.grace_days'");
        try {
            long biz = salon("Sm Grace", "AZ", "AZN");
            String subId = "sub_" + UUID.randomUUID();
            webhook.process(subEvent(evt(), Kind.SUBSCRIPTION_UPSERT, sub(subId, "ACTIVE", biz, null, false)));
            webhook.process(invoiceEvent(evt(), Kind.INVOICE_PAYMENT_FAILED, subId));

            Long days = jdbc.queryForObject(
                    "SELECT EXTRACT(DAY FROM (grace_until - past_due_since))::bigint FROM business_subscriptions WHERE business_id = ?",
                    Long.class, biz);
            assertThat(days).isEqualTo(3L);
        } finally {
            jdbc.update("UPDATE platform_settings SET value = '7' WHERE key = 'billing.grace_days'");
        }
    }

    @Test
    void deletedIsTerminalAndALateUpdateCannotReviveIt() {
        long biz = salon("Sm Two", "AZ", "AZN");
        String subId = "sub_" + UUID.randomUUID();
        webhook.process(subEvent(evt(), Kind.SUBSCRIPTION_UPSERT, sub(subId, "ACTIVE", biz, null, false)));

        webhook.process(subEvent(evt(), Kind.SUBSCRIPTION_DELETED, sub(subId, "CANCELLED", biz, null, false)));
        assertThat(row(biz).get("status")).isEqualTo("CANCELLED");

        webhook.process(subEvent(evt(), Kind.SUBSCRIPTION_UPSERT, sub(subId, "ACTIVE", biz, null, false)));
        assertThat(row(biz).get("status")).isEqualTo("CANCELLED");
        // ...and a paid invoice that arrives late does not revive it either.
        webhook.process(invoiceEvent(evt(), Kind.INVOICE_PAID, subId));
        assertThat(row(biz).get("status")).isEqualTo("CANCELLED");
    }

    @Test
    void aRedeliveredEventIsAppliedOnce() {
        long biz = salon("Sm Three", "AZ", "AZN");
        String subId = "sub_" + UUID.randomUUID();
        webhook.process(subEvent(evt(), Kind.SUBSCRIPTION_UPSERT, sub(subId, "ACTIVE", biz, null, false)));
        String failed = evt();
        assertThat(webhook.process(invoiceEvent(failed, Kind.INVOICE_PAYMENT_FAILED, subId))).isEqualTo("received");
        webhook.process(invoiceEvent(evt(), Kind.INVOICE_PAID, subId));

        // Stripe redelivers the old failure after the payment: it must be ignored, not flip the salon back.
        assertThat(webhook.process(invoiceEvent(failed, Kind.INVOICE_PAYMENT_FAILED, subId))).isEqualTo("duplicate");
        assertThat(row(biz).get("status")).isEqualTo("ACTIVE");
    }

    @Test
    void planIsResolvedFromTheCheckoutMetadataAndCancelAtPeriodEndIsTracked() {
        long biz = salon("Sm Four", "AZ", "AZN");
        Map<String, Object> b = new HashMap<>();
        b.put("country", "AZ");
        b.put("planKey", "pro" + UUID.randomUUID().toString().substring(0, 6));
        b.put("nameAz", "Pro");
        b.put("monthlyPrice", "59");
        b.put("currency", "EUR");
        Map<String, Object> plan = plans.create(b);
        String subId = "sub_" + UUID.randomUUID();

        // The provider holds no price list: the plan travels in the subscription metadata set at checkout.
        BillingEvent.SubscriptionData d = new BillingEvent.SubscriptionData(subId, "cus_" + biz, "price_auto", "ACTIVE",
                Instant.now().plusSeconds(86400L * 30), null, true,
                Map.of("businessId", String.valueOf(biz), "planId", (String) plan.get("id")));
        webhook.process(subEvent(evt(), Kind.SUBSCRIPTION_UPSERT, d));

        Map<String, Object> r = row(biz);
        assertThat(r.get("plan_key")).isEqualTo(b.get("planKey"));
        assertThat(r.get("plan_id")).isNotNull();
        assertThat(r.get("cancel_at_period_end")).isEqualTo(true);
    }

    @Test
    void anUnknownSubscriptionDoesNotCreateARow() {
        String subId = "sub_" + UUID.randomUUID();
        BillingEvent.SubscriptionData d = new BillingEvent.SubscriptionData(subId, "cus_unknown", null, "ACTIVE",
                Instant.now(), null, false, Map.of());

        webhook.process(subEvent(evt(), Kind.SUBSCRIPTION_UPSERT, d));

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM business_subscriptions WHERE stripe_subscription_id = ?",
                Integer.class, subId)).isZero();
    }
}
