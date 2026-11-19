package com.booksy.growth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.growth.api.PromotionApi;
import com.booksy.growth.service.PromotionService;
import com.booksy.subscription.BillingTestBase;
import com.booksy.subscription.service.BillingCatalogService;

/** is_promoted is derived: it follows an active paid promotion or an admin grant, nothing else. */
class PaidPromotionTest extends BillingTestBase {

    @Autowired PromotionService promotions;
    @Autowired PromotionApi promotionApi;
    @Autowired BillingCatalogService catalog;

    private long promotedSalon(String name, String country, String currency) {
        long biz = salon(name, country, currency);
        jdbc.update("INSERT INTO feature_flags (flag_key, scope_type, scope_id, enabled) VALUES ('promotions', 'business', ?, true)",
                String.valueOf(biz));
        return biz;
    }

    private UUID pack(String country, int days, String price) {
        Map<String, Object> p = catalog.createPromotionPackage(Map.of("country", country, "nameAz", days + " gün",
                "days", days, "price", price, "currency", "EUR"));
        return UUID.fromString((String) p.get("id"));
    }

    private boolean isPromoted(long biz) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT is_promoted FROM businesses WHERE id = ?", Boolean.class, biz));
    }

    @Test
    void buyingDoesNotPromoteUntilThePaymentWebhookActivates() {
        long biz = promotedSalon("Pp One", "AZ", "AZN");
        Map<String, Object> bought = promotions.buyPackage(biz, pack("AZ", 7, "5"), "owner@x.test");
        long id = ((Number) bought.get("id")).longValue();

        assertThat(isPromoted(biz)).isFalse();
        assertThat(bought.get("status")).isEqualTo("PENDING");

        assertThat(promotionApi.activatePaidPromotion(id, "pi_1")).isTrue();

        assertThat(isPromoted(biz)).isTrue();
        assertThat(jdbc.queryForObject("SELECT featured_until IS NOT NULL FROM businesses WHERE id = ?", Boolean.class, biz)).isTrue();
        assertThat(jdbc.queryForObject("SELECT source FROM salon_promotions WHERE id = ?", String.class, id)).isEqualTo("PAID");
    }

    @Test
    void aRedeliveredActivationDoesNotExtendTheRun() {
        long biz = promotedSalon("Pp Two", "AZ", "AZN");
        long id = ((Number) promotions.buyPackage(biz, pack("AZ", 7, "5"), "o").get("id")).longValue();
        promotionApi.activatePaidPromotion(id, "pi_1");
        Object endsFirst = jdbc.queryForObject("SELECT ends_at FROM salon_promotions WHERE id = ?", Object.class, id);

        promotionApi.activatePaidPromotion(id, "pi_1");

        assertThat(jdbc.queryForObject("SELECT ends_at FROM salon_promotions WHERE id = ?", Object.class, id)).isEqualTo(endsFirst);
    }

    @Test
    void theFlagTurnsOffWhenThePaidWindowEnds() {
        long biz = promotedSalon("Pp Three", "AZ", "AZN");
        long id = ((Number) promotions.buyPackage(biz, pack("AZ", 7, "5"), "o").get("id")).longValue();
        promotionApi.activatePaidPromotion(id, "pi_1");
        assertThat(isPromoted(biz)).isTrue();

        jdbc.update("UPDATE salon_promotions SET starts_at = now() - interval '8 days', ends_at = now() - interval '1 day' WHERE id = ?", id);
        promotions.expire();

        assertThat(isPromoted(biz)).isFalse();
        assertThat(jdbc.queryForObject("SELECT status FROM salon_promotions WHERE id = ?", String.class, id)).isEqualTo("ENDED");
    }

    @Test
    void anAdminGrantIsRecordedAsFreeAndCanBeRevokedWithoutTouchingPaid() {
        long biz = promotedSalon("Pp Four", "AZ", "AZN");

        promotionApi.grantFreePromotion(biz, 30, "admin@booqi.test", "launch partner");

        assertThat(isPromoted(biz)).isTrue();
        Map<String, Object> row = jdbc.queryForMap(
                "SELECT source, amount, granted_by, grant_note FROM salon_promotions WHERE business_id = ?", biz);
        assertThat(row.get("source")).isEqualTo("FREE_GRANT");
        assertThat(row.get("granted_by")).isEqualTo("admin@booqi.test");
        assertThat(((java.math.BigDecimal) row.get("amount")).signum()).isZero();

        promotionApi.revokeFreePromotion(biz);
        assertThat(isPromoted(biz)).isFalse();
    }

    @Test
    void revokingTheGrantKeepsAPaidPromotionRunning() {
        long biz = promotedSalon("Pp Five", "AZ", "AZN");
        long id = ((Number) promotions.buyPackage(biz, pack("AZ", 30, "10"), "o").get("id")).longValue();
        promotionApi.activatePaidPromotion(id, "pi_9");
        promotionApi.grantFreePromotion(biz, 7, "admin", null);

        promotionApi.revokeFreePromotion(biz);

        assertThat(isPromoted(biz)).isTrue();
    }

    @Test
    void aSalonCannotBuyAnotherCountrysPackage() {
        long biz = promotedSalon("Pp Six", "AZ", "AZN");
        UUID polish = pack("PL", 7, "20");

        assertThatThrownBy(() -> promotions.buyPackage(biz, polish, "o"))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("not available");
    }

    @Test
    void theFreeSwitchIsGone() {
        // No call path sets the flag directly any more: a bare UPDATE is re-derived by the sync.
        long biz = promotedSalon("Pp Seven", "AZ", "AZN");
        jdbc.update("UPDATE businesses SET is_promoted = true WHERE id = ?", biz);

        promotions.syncAllPromotedFlags();

        assertThat(isPromoted(biz)).isFalse();
    }
}
