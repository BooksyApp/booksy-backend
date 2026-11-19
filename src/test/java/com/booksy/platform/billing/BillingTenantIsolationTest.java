package com.booksy.platform.billing;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import com.booksy.platform.payments.billing.BillingEvent;
import com.booksy.subscription.service.BillingInvoiceService;
import com.booksy.subscription.service.BillingOverviewService;
import com.booksy.subscription.service.MessagePackService;

/**
 * Every hub billing read is keyed by the caller's own salon id (the tenant filter has already
 * verified the path), so salon A can never see salon B's invoices, plan, balances or purchases.
 */
class BillingTenantIsolationTest extends BillingTestBase {

    @Autowired BillingInvoiceService invoices;
    @Autowired BillingOverviewService overview;
    @Autowired MessagePackService packs;

    private void invoice(long biz, String number) {
        jdbc.update("INSERT INTO business_billing_customers (business_id, provider, provider_customer_id) VALUES (?, 'stripe', ?) "
                + "ON CONFLICT DO NOTHING", biz, "cus_iso_" + biz);
        invoices.upsert(new BillingEvent.InvoiceData("in_" + number + biz, "cus_iso_" + biz, null, number, "PAID",
                BigDecimal.ZERO, new BigDecimal("29.00"), "EUR", null, null, "https://i.test/" + number, null, 1,
                Instant.now(), Instant.now()));
    }

    @Test
    void invoiceHistoryIsPerSalon() {
        long a = salon("Ti One", "AZ", "AZN");
        long b = salon("Ti Two", "AZ", "AZN");
        invoice(a, "A-1");
        invoice(b, "B-1");
        invoice(b, "B-2");

        List<Map<String, Object>> forA = invoices.list(a);
        List<Map<String, Object>> forB = invoices.list(b);

        assertThat(forA).extracting(m -> m.get("number")).containsExactly("A-1");
        assertThat(forB).extracting(m -> m.get("number")).containsExactlyInAnyOrder("B-1", "B-2");
    }

    @Test
    void messageBalancesAndPurchasesArePerSalon() {
        long a = salon("Ti Three", "AZ", "AZN");
        long b = salon("Ti Four", "AZ", "AZN");
        jdbc.update("INSERT INTO message_balances (business_id, channel, balance) VALUES (?, 'SMS', 40)", b);
        jdbc.update("INSERT INTO message_pack_purchases (business_id, channel, quantity, amount, currency, status) "
                + "VALUES (?, 'SMS', 40, 6, 'EUR', 'PAID')", b);

        assertThat(packs.balances(a).get("SMS")).isEqualTo(0);
        assertThat(packs.purchases(a)).isEmpty();
        assertThat(packs.balances(b).get("SMS")).isEqualTo(40);
        assertThat(packs.purchases(b)).hasSize(1);
    }

    @Test
    void theOverviewCarriesOnlyTheSalonsOwnSubscription() {
        long a = salon("Ti Five", "AZ", "AZN");
        long b = salon("Ti Six", "AZ", "AZN");
        jdbc.update("INSERT INTO business_subscriptions (business_id, plan_key, status, stripe_subscription_id) "
                + "VALUES (?, 'secret-plan-b', 'PAST_DUE', 'sub_iso_b')", b);

        Map<String, Object> forA = overview.hubOverview(a);
        Map<String, Object> forB = overview.hubOverview(b);

        assertThat(((Map<?, ?>) forA.get("subscription")).get("status")).isEqualTo("NONE");
        assertThat(forA.toString()).doesNotContain("secret-plan-b").doesNotContain("sub_iso_b");
        assertThat(((Map<?, ?>) forB.get("subscription")).get("planKey")).isEqualTo("secret-plan-b");
    }

    @Test
    void theOverviewNeverExposesProviderIdsOrInternalIds() {
        long a = salon("Ti Seven", "AZ", "AZN");

        String json = overview.hubOverview(a).toString();

        assertThat(json).doesNotContain("provider_price_id").doesNotContain("stripe_customer_id");
    }
}
