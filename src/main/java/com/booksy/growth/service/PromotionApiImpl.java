package com.booksy.growth.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import com.booksy.growth.api.PromotionApi;

/** {@link PromotionApi} over {@link PromotionService}. */
@Component
@RequiredArgsConstructor
@Slf4j
public class PromotionApiImpl implements PromotionApi {

    private final PromotionService promotions;

    @Override
    public boolean activatePaidPromotion(long promotionId, String paymentIntentId) {
        try {
            promotions.activate(promotionId, paymentIntentId);
            return true;
        } catch (Exception e) {
            // Contract says never throw. A promotion that fails to start is a support
            // ticket; a webhook that fails is three days of Stripe retries for every event
            // behind it.
            log.warn("Could not activate promotion {}: {}", promotionId, e.getMessage());
            return false;
        }
    }

    @Override
    public java.util.List<Long> rankPromoted(java.util.List<Long> promotedBusinessIds, int limit) {
        if (promotedBusinessIds == null || promotedBusinessIds.isEmpty()) return java.util.List.of();
        try {
            return promotions.rank(promotedBusinessIds, limit);
        } catch (Exception e) {
            // The list still works, just without the rotation — better than no list.
            log.debug("Could not rank promotions: {}", e.getMessage());
            return promotedBusinessIds.subList(0, Math.min(limit, promotedBusinessIds.size()));
        }
    }

    @Override
    public int maxPerList() {
        try {
            return promotions.maxPerList();
        } catch (Exception e) {
            return 1;
        }
    }

    @Override
    public void recordImpressions(java.util.List<Long> businessIds, String surface) {
        promotions.record(businessIds, surface, false);
    }

    @Override
    public void recordClick(long businessId, String surface) {
        promotions.record(java.util.List.of(businessId), surface, true);
    }

    @Override
    public void grantFreePromotion(long businessId, int days, String actor, String note) {
        promotions.grantFree(businessId, days, actor, note);
    }

    @Override
    public void revokeFreePromotion(long businessId) {
        promotions.revokeFree(businessId);
    }

    @Override
    public void startPaidCustomPromotion(long businessId, int days, java.math.BigDecimal amount, String currency,
                                         String paymentRef) {
        promotions.startPaidCustom(businessId, days, amount, currency, paymentRef);
    }
}
