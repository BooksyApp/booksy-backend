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
    private final PromotionEventService events;
    private final PromotionReportService reports;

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
    public java.util.Map<Long, String> issueTokens(java.util.Map<Long, Integer> positions, String placement) {
        try {
            return events.issueTokens(positions, placement, viewerHeader("X-Booqi-Viewer"), java.time.Instant.now());
        } catch (Exception e) {
            // A list without tokens is still a list; the advert just goes uncounted.
            log.debug("Could not issue promotion tokens: {}", e.getMessage());
            return java.util.Map.of();
        }
    }

    @Override
    public void attributeBooking(long businessId, long bookingId, String customerEmail) {
        try {
            events.attributeBooking(businessId, bookingId, customerEmail, viewerHeader("X-Booqi-Viewer"),
                    java.time.Instant.now());
        } catch (Exception e) {
            log.warn("Could not attribute booking {}: {}", bookingId, e.getMessage());
        }
    }

    @Override
    public java.util.List<java.util.Map<String, Object>> reports(Long businessId, String status, int limit) {
        return reports.list(businessId, null, status, limit);
    }

    private static String viewerHeader(String name) {
        var attrs = org.springframework.web.context.request.RequestContextHolder.getRequestAttributes();
        if (attrs instanceof org.springframework.web.context.request.ServletRequestAttributes s) {
            return s.getRequest().getHeader(name);
        }
        return null;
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
