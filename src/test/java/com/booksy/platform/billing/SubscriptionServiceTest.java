package com.booksy.platform.billing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.subscription.service.BillingPlanService;
import com.booksy.subscription.service.SubscriptionService;


/** Choosing, changing and cancelling a plan from the hub. */
class SubscriptionServiceTest extends BillingTestBase {

    @Autowired SubscriptionService subscriptions;
    @Autowired BillingPlanService plans;

    private UUID plan(String country, String price, int trialDays) {
        Map<String, Object> b = new HashMap<>();
        b.put("country", country);
        b.put("planKey", "p" + UUID.randomUUID().toString().substring(0, 8));
        b.put("nameAz", "Plan");
        b.put("monthlyPrice", price);
        b.put("currency", "EUR");
        b.put("trialDays", trialDays);
        return UUID.fromString((String) plans.create(b).get("id"));
    }

    @Test
    void aFreePlanActivatesWithoutTheProvider() {
        long biz = salon("Ss One", "AZ", "AZN");
        provider.calls.clear();

        Map<String, Object> r = subscriptions.choosePlan(biz, plan("AZ", "0", 0), null, null);

        assertThat(r.get("action")).isEqualTo("FREE_ACTIVATED");
        assertThat(provider.calls).isEmpty();
        assertThat(subscriptions.getStatus(biz).status()).isEqualTo("ACTIVE");
    }

    @Test
    void aPaidPlanOpensCheckoutAndNothingIsActiveYet() {
        long biz = salon("Ss Two", "AZ", "AZN");

        Map<String, Object> r = subscriptions.choosePlan(biz, plan("AZ", "29", 14), "https://getbooqi.tech/ok", "https://getbooqi.tech/no");

        assertThat(r.get("action")).isEqualTo("CHECKOUT");
        assertThat(r.get("checkoutUrl")).isEqualTo("https://pay.test/sub");
        assertThat(subscriptions.getStatus(biz).status()).isEqualTo("NONE");   // only the webhook activates it
        assertThat(provider.count("cus")).isEqualTo(1);
    }

    @Test
    void anotherCountrysPlanIsNotAvailable() {
        long biz = salon("Ss Three", "AZ", "AZN");
        UUID polish = plan("PL", "29", 0);

        assertThatThrownBy(() -> subscriptions.choosePlan(biz, polish, null, null))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("not available");
    }

    @Test
    void aPlanThatIsNotSyncedYetCannotBeBought() {
        provider.enabled = false;
        UUID unsynced = plan("AZ", "29", 0);
        provider.enabled = true;
        long biz = salon("Ss Four", "AZ", "AZN");

        assertThatThrownBy(() -> subscriptions.choosePlan(biz, unsynced, null, null))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("not available for purchase");
    }

    private long subscribed(String name, UUID planId) {
        long biz = salon(name, "AZ", "AZN");
        Long id = jdbc.queryForObject("SELECT id FROM billing_plans WHERE public_id = ?", Long.class, planId);
        jdbc.update("INSERT INTO business_subscriptions (business_id, plan_key, plan_id, status, stripe_subscription_id) "
                + "VALUES (?, 'x', ?, 'ACTIVE', ?)", biz, id, "sub_" + UUID.randomUUID());
        return biz;
    }

    @Test
    void anUpgradeChangesThePriceInPlaceAndProrates() {
        long biz = subscribed("Ss Five", plan("AZ", "29", 0));
        provider.calls.clear();

        Map<String, Object> r = subscriptions.choosePlan(biz, plan("AZ", "59", 0), null, null);

        assertThat(r.get("action")).isEqualTo("CHANGED");
        assertThat(r.get("upgrade")).isEqualTo(true);
        assertThat(provider.count("change")).isEqualTo(1);
        assertThat(provider.count("cus")).isZero();
    }

    @Test
    void aDowngradeIsNotProrated() {
        long biz = subscribed("Ss Six", plan("AZ", "59", 0));

        Map<String, Object> r = subscriptions.choosePlan(biz, plan("AZ", "29", 0), null, null);

        assertThat(r.get("upgrade")).isEqualTo(false);
    }

    @Test
    void movingToTheFreePlanCancelsAtPeriodEnd() {
        long biz = subscribed("Ss Seven", plan("AZ", "29", 0));

        Map<String, Object> r = subscriptions.choosePlan(biz, plan("AZ", "0", 0), null, null);

        assertThat(r.get("action")).isEqualTo("CANCEL_SCHEDULED");
        assertThat(provider.count("cancel")).isEqualTo(1);
    }

    @Test
    void cancelAndResumeOnlyWorkForASalonThatHasASubscription() {
        long with = subscribed("Ss Eight", plan("AZ", "29", 0));
        long without = salon("Ss Nine", "AZ", "AZN");

        subscriptions.cancel(with);
        assertThat(subscriptions.subscriptionView(with).get("cancelAtPeriodEnd")).isEqualTo(true);
        subscriptions.resume(with);
        assertThat(subscriptions.subscriptionView(with).get("cancelAtPeriodEnd")).isEqualTo(false);

        assertThatThrownBy(() -> subscriptions.cancel(without)).isInstanceOf(ResponseStatusException.class);
    }
}
