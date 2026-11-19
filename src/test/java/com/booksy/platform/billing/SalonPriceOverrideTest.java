package com.booksy.platform.billing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.growth.service.PromotionService;
import com.booksy.platform.payments.billing.BillingEvent;
import com.booksy.platform.pricing.SalonPriceOverrides.Kind;
import com.booksy.subscription.api.BillingPurchaseApi;
import com.booksy.subscription.service.BillingCatalogService;
import com.booksy.subscription.service.BillingOverviewService;
import com.booksy.subscription.service.BillingPlanService;
import com.booksy.subscription.service.CustomChargeService;
import com.booksy.subscription.service.MessagePackService;
import com.booksy.subscription.service.SalonPricingAdminService;
import com.booksy.subscription.service.SubscriptionService;
import com.booksy.subscription.service.SubscriptionWebhookService;

/**
 * Prices live only in booqi: an override beats the country default, every charge carries its amount
 * inline, a custom charge is paid once, a live subscription is re-priced per the admin's mode, and a
 * salon only ever sees and pays its own charges.
 */
class SalonPriceOverrideTest extends BillingTestBase {

    @Autowired SalonPricingAdminService pricing;
    @Autowired SubscriptionService subscriptions;
    @Autowired BillingPlanService plans;
    @Autowired BillingCatalogService catalog;
    @Autowired MessagePackService packs;
    @Autowired PromotionService promotions;
    @Autowired CustomChargeService charges;
    @Autowired BillingOverviewService overview;
    @Autowired SubscriptionWebhookService webhook;
    @Autowired BillingPurchaseApi purchaseApi;

    private UUID plan(String price) {
        Map<String, Object> b = new HashMap<>();
        b.put("country", "AZ");
        b.put("planKey", "p" + UUID.randomUUID().toString().substring(0, 8));
        b.put("nameAz", "Plan");
        b.put("nameEn", "Plan");
        b.put("monthlyPrice", price);
        b.put("currency", "AZN");
        return UUID.fromString((String) plans.create(b).get("id"));
    }

    private UUID pack(String price) {
        return UUID.fromString((String) catalog.createMessagePack(Map.of("country", "AZ", "channel", "SMS",
                "nameAz", "100 sms", "quantity", 100, "price", price, "currency", "AZN")).get("id"));
    }

    private UUID promoPackage(String price) {
        return UUID.fromString((String) catalog.createPromotionPackage(Map.of("country", "AZ", "nameAz", "7 gün",
                "days", 7, "price", price, "currency", "AZN")).get("id"));
    }

    private long internalId(String table, UUID publicId) {
        return jdbc.queryForObject("SELECT id FROM " + table + " WHERE public_id = ?", Long.class, publicId);
    }

    // ----- override beats the country default -----

    @Test
    void anOverrideBeatsTheCountryDefaultForPlanPromotionAndPack() {
        long biz = salon("Po One", "AZ", "AZN");
        long other = salon("Po Two", "AZ", "AZN");
        jdbc.update("INSERT INTO feature_flags (flag_key, scope_type, scope_id, enabled) VALUES ('promotions', 'business', ?, true)",
                String.valueOf(biz));
        UUID planId = plan("29");
        UUID packId = pack("6");
        UUID promoId = promoPackage("50");

        pricing.setOverride(biz, Kind.PLAN, planId, new BigDecimal("20"), "AZN", false, "admin@booqi.test");
        pricing.setOverride(biz, Kind.MESSAGE_PACK, packId, new BigDecimal("4"), "AZN", false, "admin@booqi.test");
        pricing.setOverride(biz, Kind.PROMO_PACKAGE, promoId, new BigDecimal("30"), "AZN", false, "admin@booqi.test");

        Map<String, Object> mine = plans.activeForSalon(biz, "AZ").stream()
                .filter(p -> p.get("id").equals(planId.toString())).findFirst().orElseThrow();
        assertThat((BigDecimal) mine.get("monthlyPrice")).isEqualByComparingTo("20");
        assertThat(mine.get("overridden")).isEqualTo(true);
        assertThat((BigDecimal) mine.get("defaultPrice")).isEqualByComparingTo("29");

        Map<String, Object> others = plans.activeForSalon(other, "AZ").stream()
                .filter(p -> p.get("id").equals(planId.toString())).findFirst().orElseThrow();
        assertThat((BigDecimal) others.get("monthlyPrice")).isEqualByComparingTo("29");
        assertThat(others.get("overridden")).isEqualTo(false);

        Map<String, Object> pk = packs.packsForSalon(biz, "AZ").stream()
                .filter(p -> p.get("id").equals(packId.toString())).findFirst().orElseThrow();
        assertThat((BigDecimal) pk.get("price")).isEqualByComparingTo("4");

        Map<String, Object> pr = promotions.packagesFor(biz, "AZ").stream()
                .filter(p -> p.get("id").equals(promoId.toString())).findFirst().orElseThrow();
        assertThat((BigDecimal) pr.get("price")).isEqualByComparingTo("30");
        assertThat(pr.get("overridden")).isEqualTo(true);

        // clearing goes back to the default
        pricing.setOverride(biz, Kind.PLAN, planId, null, null, false, "admin@booqi.test");
        Map<String, Object> back = plans.activeForSalon(biz, "AZ").stream()
                .filter(p -> p.get("id").equals(planId.toString())).findFirst().orElseThrow();
        assertThat((BigDecimal) back.get("monthlyPrice")).isEqualByComparingTo("29");
    }

    @Test
    void aCatalogueRowOfAnotherCountryCannotBePricedForTheSalon() {
        long biz = salon("Po Three", "AZ", "AZN");
        Map<String, Object> b = new HashMap<>();
        b.put("country", "PL");
        b.put("planKey", "pl" + UUID.randomUUID().toString().substring(0, 6));
        b.put("nameAz", "PL plan");
        b.put("monthlyPrice", "29");
        b.put("currency", "PLN");
        UUID polish = UUID.fromString((String) plans.create(b).get("id"));

        assertThatThrownBy(() -> pricing.setOverride(biz, Kind.PLAN, polish, new BigDecimal("1"), "AZN", false, "a"))
                .isInstanceOf(ResponseStatusException.class);
    }

    // ----- checkouts carry the inline amount -----

    @Test
    void aPackCheckoutCarriesTheOverrideAmountInline() {
        long biz = salon("Po Four", "AZ", "AZN");
        UUID packId = pack("6");
        pricing.setOverride(biz, Kind.MESSAGE_PACK, packId, new BigDecimal("4.50"), "AZN", false, "a");

        packs.startPurchase(biz, packId, null, null);

        assertThat(provider.oneOffs).hasSize(1);
        assertThat(provider.oneOffs.get(0).amount()).isEqualByComparingTo("4.50");
        assertThat(provider.oneOffs.get(0).currency()).isEqualTo("AZN");
        assertThat(jdbc.queryForObject("SELECT amount FROM message_pack_purchases WHERE business_id = ?", BigDecimal.class, biz))
                .isEqualByComparingTo("4.50");
    }

    @Test
    void aSubscriptionCheckoutCarriesTheOverrideAmountInline() {
        long biz = salon("Po Five", "AZ", "AZN");
        UUID planId = plan("29");
        pricing.setOverride(biz, Kind.PLAN, planId, new BigDecimal("20"), "AZN", false, "a");

        Map<String, Object> r = subscriptions.choosePlan(biz, planId, null, null);

        assertThat(r.get("action")).isEqualTo("CHECKOUT");
        assertThat(provider.subscriptionCheckouts).hasSize(1);
        assertThat(provider.subscriptionCheckouts.get(0).price().amount()).isEqualByComparingTo("20");
        assertThat(provider.subscriptionCheckouts.get(0).price().currency()).isEqualTo("AZN");
    }

    @Test
    void aPromotionCheckoutCarriesTheOverrideAmountInline() {
        long biz = salon("Po Six", "AZ", "AZN");
        jdbc.update("INSERT INTO feature_flags (flag_key, scope_type, scope_id, enabled) VALUES ('promotions', 'business', ?, true)",
                String.valueOf(biz));
        UUID promoId = promoPackage("50");
        pricing.setOverride(biz, Kind.PROMO_PACKAGE, promoId, new BigDecimal("30"), "AZN", false, "a");

        long id = ((Number) promotions.buyPackage(biz, promoId, "o").get("id")).longValue();
        promotions.checkoutUrl(biz, id, "o@x.test", null, null);

        assertThat(provider.oneOffs).hasSize(1);
        assertThat(provider.oneOffs.get(0).amount()).isEqualByComparingTo("30");
    }

    // ----- custom charge: inline amount, paid once, tenant isolation -----

    private Map<String, Object> charge(long biz, String amount, Integer days) {
        return charges.create(biz, "Photo shoot", new BigDecimal(amount), "AZN", days, "admin@booqi.test");
    }

    private void paid(long biz, Map<String, Object> charge, String eventId) {
        long id = jdbc.queryForObject("SELECT id FROM billing_custom_charges WHERE public_id = ?", Long.class,
                UUID.fromString((String) charge.get("id")));
        webhook.process(new BillingEvent(eventId, BillingEvent.Kind.CHECKOUT_COMPLETED, "checkout.session.completed", null, null,
                new BillingEvent.CheckoutData("cs_" + eventId, "payment", "pi_" + eventId, null,
                        Map.of("paymentType", "custom_charge", "chargeId", String.valueOf(id), "businessId", String.valueOf(biz)))));
    }

    @Test
    void aCustomChargeIsPaidThroughACheckoutWithItsOwnAmountAndMarkedPaidOnce() {
        long biz = salon("Po Seven", "AZ", "AZN");
        Map<String, Object> c = charge(biz, "75.00", null);

        Map<String, Object> link = charges.startPayment(biz, UUID.fromString((String) c.get("id")), null, null);

        assertThat(link.get("checkoutUrl")).isEqualTo("https://pay.test/one");
        assertThat(provider.oneOffs.get(0).amount()).isEqualByComparingTo("75.00");
        assertThat(provider.oneOffs.get(0).description()).isEqualTo("Photo shoot");
        assertThat(provider.oneOffs.get(0).metadata().get("paymentType")).isEqualTo("custom_charge");

        paid(biz, c, "evt_a");
        paid(biz, c, "evt_b");   // a second, different event for the same charge
        paid(biz, c, "evt_a");   // a redelivery

        assertThat(jdbc.queryForObject("SELECT status FROM billing_custom_charges WHERE public_id = ?", String.class,
                UUID.fromString((String) c.get("id")))).isEqualTo("PAID");
        assertThat(charges.pendingForSalon(biz)).isEmpty();
        assertThat(jdbc.queryForObject("SELECT provider_payment_id FROM billing_custom_charges WHERE business_id = ?",
                String.class, biz)).isEqualTo("pi_evt_a");   // the first payment won; later ones changed nothing
    }

    @Test
    void aCustomChargeWithDaysStartsPromotionExactlyOnce() {
        long biz = salon("Po Eight", "AZ", "AZN");
        Map<String, Object> c = charge(biz, "40", 14);

        paid(biz, c, "evt_p1");
        paid(biz, c, "evt_p2");

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM salon_promotions WHERE business_id = ? AND source = 'PAID'",
                Integer.class, biz)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT is_promoted FROM businesses WHERE id = ?", Boolean.class, biz)).isTrue();
    }

    @Test
    void aChargeEventNamingAnotherSalonIsIgnored() {
        long biz = salon("Po Nine", "AZ", "AZN");
        long other = salon("Po Ten", "AZ", "AZN");
        Map<String, Object> c = charge(biz, "10", null);

        paid(other, c, "evt_forged");

        assertThat(charges.pendingForSalon(biz)).hasSize(1);
    }

    @Test
    void aSalonSeesAndPaysOnlyItsOwnCharges() {
        long a = salon("Po Eleven", "AZ", "AZN");
        long b = salon("Po Twelve", "AZ", "AZN");
        Map<String, Object> forB = charge(b, "99", null);
        charge(a, "5", null);

        assertThat(charges.pendingForSalon(a)).hasSize(1);
        assertThat(charges.pendingForSalon(a).get(0).get("description")).isEqualTo("Photo shoot");
        assertThat(((List<?>) overview.hubOverview(a).get("pendingCharges"))).hasSize(1);
        assertThat(overview.hubOverview(a).toString()).doesNotContain((String) forB.get("id"));

        assertThatThrownBy(() -> charges.startPayment(a, UUID.fromString((String) forB.get("id")), null, null))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("No such charge");
        assertThat(provider.oneOffs).isEmpty();
        assertThat(charges.cancel(a, UUID.fromString((String) forB.get("id")))).isFalse();
        assertThat(charges.pendingForSalon(b)).hasSize(1);
    }

    @Test
    void aPriceOverrideOfOneSalonIsInvisibleToAnother() {
        long a = salon("Po Thirteen", "AZ", "AZN");
        long b = salon("Po Fourteen", "AZ", "AZN");
        UUID planId = plan("29");
        pricing.setOverride(a, Kind.PLAN, planId, new BigDecimal("1.11"), "AZN", false, "admin");

        assertThat(overview.hubOverview(b).toString()).doesNotContain("1.11");
        assertThat(pricing.pricing(b).toString()).doesNotContain("1.11");
    }

    // ----- subscription amount change per the admin's mode -----

    private long subscribed(String name, UUID planId) {
        long biz = salon(name, "AZ", "AZN");
        jdbc.update("INSERT INTO business_subscriptions (business_id, plan_key, plan_id, status, stripe_subscription_id) "
                + "VALUES (?, 'x', ?, 'ACTIVE', ?)", biz, internalId("billing_plans", planId), "sub_" + UUID.randomUUID());
        return biz;
    }

    @Test
    void applyNowRepricesTheLiveSubscriptionWithProration() {
        UUID planId = plan("29");
        long biz = subscribed("Po Fifteen", planId);

        Map<String, Object> r = pricing.setOverride(biz, Kind.PLAN, planId, new BigDecimal("20"), "AZN", true, "admin");

        assertThat(r.get("subscription")).isEqualTo("APPLIED_NOW");
        assertThat(provider.priceChanges).hasSize(1);
        assertThat(provider.priceChanges.get(0).prorate()).isTrue();
        assertThat(provider.priceChanges.get(0).price().amount()).isEqualByComparingTo("20");
    }

    @Test
    void fromNextPeriodChangesTheAmountWithoutProration() {
        UUID planId = plan("29");
        long biz = subscribed("Po Sixteen", planId);

        Map<String, Object> r = pricing.setOverride(biz, Kind.PLAN, planId, new BigDecimal("35"), "AZN", false, "admin");

        assertThat(r.get("subscription")).isEqualTo("FROM_NEXT_PERIOD");
        assertThat(provider.priceChanges).hasSize(1);
        assertThat(provider.priceChanges.get(0).prorate()).isFalse();
        assertThat(provider.priceChanges.get(0).price().amount()).isEqualByComparingTo("35");
    }

    @Test
    void clearingAnOverrideRepricesBackToTheDefaultAndNoSubscriptionMeansNoProviderCall() {
        UUID planId = plan("29");
        long biz = subscribed("Po Seventeen", planId);
        pricing.setOverride(biz, Kind.PLAN, planId, new BigDecimal("20"), "AZN", false, "admin");
        provider.priceChanges.clear();

        pricing.setOverride(biz, Kind.PLAN, planId, null, null, true, "admin");
        assertThat(provider.priceChanges).hasSize(1);
        assertThat(provider.priceChanges.get(0).price().amount()).isEqualByComparingTo("29");

        long none = salon("Po Eighteen", "AZ", "AZN");
        provider.priceChanges.clear();
        Map<String, Object> r = pricing.setOverride(none, Kind.PLAN, planId, new BigDecimal("10"), "AZN", true, "admin");
        assertThat(r.get("subscription")).isEqualTo("NO_SUBSCRIPTION");
        assertThat(provider.priceChanges).isEmpty();
    }
}
