package com.booksy.platform.billing;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import com.booksy.subscription.service.BillingPlanService;

/** Plan sync mirrors a plan into the provider exactly once, and again only when the price changes. */
class BillingPlanSyncTest extends BillingTestBase {

    @Autowired BillingPlanService plans;

    private Map<String, Object> body(String key, String price) {
        Map<String, Object> b = new HashMap<>();
        b.put("country", "AZ");
        b.put("planKey", key + UUID.randomUUID().toString().substring(0, 6));
        b.put("nameAz", "Salon");
        b.put("nameEn", "Salon");
        b.put("monthlyPrice", price);
        b.put("currency", "EUR");
        b.put("trialDays", 14);
        return b;
    }

    @Test
    void creatingAPlanCreatesOneProductAndOnePrice() {
        Map<String, Object> plan = plans.create(body("salon", "29"));

        assertThat(provider.count("prod")).isEqualTo(1);
        assertThat(provider.count("price")).isEqualTo(1);
        assertThat(plan.get("synced")).isEqualTo(true);
        assertThat(plan.get("syncError")).isNull();
    }

    @Test
    void syncingAgainCreatesNothing() {
        Map<String, Object> plan = plans.create(body("salon", "29"));
        provider.calls.clear();

        plans.syncAndView(UUID.fromString((String) plan.get("id")));
        plans.syncAndView(UUID.fromString((String) plan.get("id")));

        assertThat(provider.count("prod")).isZero();
        assertThat(provider.count("price")).isZero();
        assertThat(provider.count("archive")).isZero();
    }

    @Test
    void aPriceChangeCreatesANewPriceAndArchivesTheOldOne() {
        Map<String, Object> plan = plans.create(body("studio", "59"));
        UUID id = UUID.fromString((String) plan.get("id"));
        String firstPrice = jdbc.queryForObject("SELECT provider_price_id FROM billing_plans WHERE public_id = ?", String.class, id);
        provider.calls.clear();

        plans.update(id, Map.of("monthlyPrice", "69"));

        String secondPrice = jdbc.queryForObject("SELECT provider_price_id FROM billing_plans WHERE public_id = ?", String.class, id);
        assertThat(secondPrice).isNotEqualTo(firstPrice);
        assertThat(provider.count("prod")).isZero();      // the Product is reused
        assertThat(provider.count("price")).isEqualTo(1);
        assertThat(provider.count("archive")).isEqualTo(1);
    }

    @Test
    void editingOnlyTheNameDoesNotTouchThePrice() {
        Map<String, Object> plan = plans.create(body("name", "29"));
        UUID id = UUID.fromString((String) plan.get("id"));
        provider.calls.clear();

        plans.update(id, Map.of("nameEn", "Renamed", "active", false));

        assertThat(provider.count("price")).isZero();
        assertThat(provider.count("rename")).isEqualTo(1);
    }

    @Test
    void aFreePlanNeedsNoProviderObjects() {
        Map<String, Object> plan = plans.create(body("solo", "0"));

        assertThat(provider.calls).isEmpty();
        assertThat(plan.get("synced")).isEqualTo(true);
    }

    @Test
    void aDisabledProviderLeavesThePlanSavedButNotSynced() {
        provider.enabled = false;

        Map<String, Object> plan = plans.create(body("late", "29"));

        assertThat(plan.get("synced")).isEqualTo(false);
        assertThat((String) plan.get("syncError")).contains("not configured");
        provider.enabled = true;
        plans.syncAndView(UUID.fromString((String) plan.get("id")));
        assertThat(provider.count("price")).isEqualTo(1);
    }
}
