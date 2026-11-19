package com.booksy.platform.billing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.subscription.api.BillingPurchaseApi;
import com.booksy.subscription.service.BillingCatalogService;
import com.booksy.subscription.service.MessagePackService;

/** A pack credits the balance once, only for the salon that bought it, only after payment. */
class MessagePackTest extends BillingTestBase {

    @Autowired MessagePackService packs;
    @Autowired BillingPurchaseApi purchases;
    @Autowired BillingCatalogService catalog;

    private UUID pack(String country, String channel, int qty, String price) {
        Map<String, Object> p = catalog.createMessagePack(Map.of("country", country, "channel", channel,
                "nameAz", qty + " mesaj", "quantity", qty, "price", price, "currency", "EUR"));
        return UUID.fromString((String) p.get("id"));
    }

    private Map<String, String> meta(Object purchaseId, long businessId) {
        return Map.of("paymentType", "message_pack", "purchaseId", String.valueOf(purchaseId), "businessId", String.valueOf(businessId));
    }

    private long purchaseId(long biz) {
        return jdbc.queryForObject("SELECT id FROM message_pack_purchases WHERE business_id = ? ORDER BY id DESC LIMIT 1", Long.class, biz);
    }

    @Test
    void nothingIsCreditedUntilThePaymentCompletes() {
        long biz = salon("Mp One", "AZ", "AZN");
        packs.startPurchase(biz, pack("AZ", "WHATSAPP", 100, "6"), "https://getbooqi.tech/ok", "https://getbooqi.tech/no");

        assertThat(packs.balances(biz).get("WHATSAPP")).isEqualTo(0);
        assertThat(jdbc.queryForObject("SELECT status FROM message_pack_purchases WHERE id = ?", String.class, purchaseId(biz)))
                .isEqualTo("PENDING");
    }

    @Test
    void aPackCreditsExactlyOnceEvenIfTheEventIsRedelivered() {
        long biz = salon("Mp Two", "AZ", "AZN");
        packs.startPurchase(biz, pack("AZ", "WHATSAPP", 100, "6"), null, null);
        long pid = purchaseId(biz);

        purchases.onCheckoutCompleted("message_pack", meta(pid, biz), "cs_1", "pi_1");
        purchases.onCheckoutCompleted("message_pack", meta(pid, biz), "cs_1", "pi_1");
        purchases.onCheckoutCompleted("message_pack", meta(pid, biz), "cs_1", "pi_1");

        assertThat(packs.balances(biz).get("WHATSAPP")).isEqualTo(100);
        assertThat(packs.balances(biz).get("SMS")).isEqualTo(0);
    }

    @Test
    void twoPacksAdd() {
        long biz = salon("Mp Three", "AZ", "AZN");
        UUID p = pack("AZ", "SMS", 50, "6");
        packs.startPurchase(biz, p, null, null);
        purchases.onCheckoutCompleted("message_pack", meta(purchaseId(biz), biz), "cs_a", "pi_a");
        packs.startPurchase(biz, p, null, null);
        purchases.onCheckoutCompleted("message_pack", meta(purchaseId(biz), biz), "cs_b", "pi_b");

        assertThat(packs.balances(biz).get("SMS")).isEqualTo(100);
    }

    @Test
    void anEventNamingAnotherSalonCreditsNobody() {
        long buyer = salon("Mp Four", "AZ", "AZN");
        long other = salon("Mp Five", "AZ", "AZN");
        packs.startPurchase(buyer, pack("AZ", "WHATSAPP", 100, "6"), null, null);

        purchases.onCheckoutCompleted("message_pack", meta(purchaseId(buyer), other), "cs_x", "pi_x");

        assertThat(packs.balances(buyer).get("WHATSAPP")).isEqualTo(0);
        assertThat(packs.balances(other).get("WHATSAPP")).isEqualTo(0);
    }

    @Test
    void anExpiredCheckoutCreditsNothingAndOtherPaymentTypesAreNotOurs() {
        long biz = salon("Mp Six", "AZ", "AZN");
        packs.startPurchase(biz, pack("AZ", "WHATSAPP", 100, "6"), null, null);
        long pid = purchaseId(biz);

        purchases.onCheckoutExpired("message_pack", meta(pid, biz), "cs_e");

        assertThat(jdbc.queryForObject("SELECT status FROM message_pack_purchases WHERE id = ?", String.class, pid)).isEqualTo("EXPIRED");
        assertThat(packs.balances(biz).get("WHATSAPP")).isEqualTo(0);
        assertThat(purchases.onCheckoutCompleted("deposit", Map.of(), "cs", "pi")).isFalse();
    }

    @Test
    void aSalonCannotBuyAnotherCountrysPackOrAnInactiveOne() {
        long biz = salon("Mp Seven", "AZ", "AZN");
        UUID polish = pack("PL", "SMS", 100, "12");

        assertThatThrownBy(() -> packs.startPurchase(biz, polish, null, null))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("not available");

        UUID az = pack("AZ", "SMS", 10, "2");
        catalog.updateMessagePack(az, Map.of("active", false));
        assertThatThrownBy(() -> packs.startPurchase(biz, az, null, null))
                .isInstanceOf(ResponseStatusException.class);
    }
}
