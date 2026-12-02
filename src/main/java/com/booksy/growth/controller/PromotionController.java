package com.booksy.growth.controller;

import java.util.List;
import java.util.Map;

import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.booksy.growth.service.PromotionService;
import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.PublicIdKind;

/**
 * A salon buying promoted placement, and reading what it bought (#128).
 *
 * <p>Mounted under {@code /api/businesses/{businessId}/…} for the same reason the money
 * endpoints are: that prefix is already scoped to the caller's own salon by the tenant
 * filter, so one salon cannot buy placement — or read the results — for another.
 */
@RestController
@RequestMapping("/api/businesses/{businessId}/promotion")
@RequiredArgsConstructor
public class PromotionController {

    /** Admin switches (feature_flags) and the online-payment switch: closed = 403, shown as "Tezliklə". */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.booksy.platform.features.FeatureGate features;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.booksy.platform.features.OnlinePaymentsGate onlinePayments;

    private void requireFeature(String key, Long businessId) {
        if (features != null) features.require(key, businessId);
    }

    private void requireOnlinePayments() {
        if (onlinePayments == null || !onlinePayments.isLive()) {
            throw com.booksy.platform.features.OnlinePaymentsGate.disabled();
        }
    }

    private final PromotionService promotions;

    /**
     * What a daily budget is likely to buy.
     *
     * <p>Re-read as the salon moves the slider: the whole point of a budget model is that
     * the answer changes with the number, and a quote that only appears after committing is
     * not a quote.
     */
    @GetMapping
    public Map<String, Object> quote(@PathVariable long businessId,
                                     @org.springframework.web.bind.annotation.RequestParam(required = false)
                                     java.math.BigDecimal dailyBudget,
                                     @org.springframework.web.bind.annotation.RequestParam(defaultValue = "7")
                                     int days) {
        requireFeature("promotions", businessId);
        return promotions.quote(businessId, dailyBudget, days);
    }

    /**
     * Reserve a fixed package (chosen from {@code packages} in the quote).
     *
     * <p>Returns it PENDING with the total to charge. Placement does not begin until the
     * money is confirmed by the payment webhook: a declined card must not buy placement,
     * and the salon cannot switch its own placement on (there is no client-callable activate).
     */
    @GrowthIdsOut.Out(PublicIdKind.SALON_PROMOTION)
    @PostMapping
    public Map<String, Object> buy(@PathVariable long businessId,
                                   @RequestBody BuyRequest body,
                                   java.security.Principal principal) {
        requireFeature("promotions", businessId);
        requireOnlinePayments();
        return promotions.buyPackage(businessId, body.packageId(),
                principal == null ? null : principal.getName());
    }

    /**
     * The Stripe page that pays for a reserved promotion.
     *
     * <p>Separate from {@code buy} so the reservation exists before the customer is sent to
     * Stripe: a session created for nothing leaves no record when the salon abandons it.
     */
    @PostMapping("/{promotionId}/checkout")
    public Map<String, Object> checkout(@PathVariable long businessId,
                                        @PathVariable @IdOf(PublicIdKind.SALON_PROMOTION) long promotionId,
                                        @RequestBody(required = false) CheckoutRequest body,
                                        java.security.Principal principal) {
        requireFeature("promotions", businessId);
        requireOnlinePayments();
        String url = promotions.checkoutUrl(businessId, promotionId,
                principal == null ? null : principal.getName(),
                body == null ? null : body.successUrl(),
                body == null ? null : body.cancelUrl());
        return Map.of("checkoutUrl", url);
    }

    /** Drop a reservation that was never paid for, so a new one can be started. */
    @PostMapping("/{promotionId}/discard")
    public Map<String, Object> discard(@PathVariable long businessId, @PathVariable @IdOf(PublicIdKind.SALON_PROMOTION) long promotionId) {
        promotions.discard(businessId, promotionId);
        return promotions.quote(businessId, null, 7);
    }

    /** Stop delivering. The paused days are added back to the end when it resumes. */
    @GrowthIdsOut.Out(PublicIdKind.SALON_PROMOTION)
    @PostMapping("/{promotionId}/pause")
    public Map<String, Object> pause(@PathVariable long businessId, @PathVariable @IdOf(PublicIdKind.SALON_PROMOTION) long promotionId) {
        return promotions.pause(businessId, promotionId);
    }

    @GrowthIdsOut.Out(PublicIdKind.SALON_PROMOTION)
    @PostMapping("/{promotionId}/resume")
    public Map<String, Object> resume(@PathVariable long businessId, @PathVariable @IdOf(PublicIdKind.SALON_PROMOTION) long promotionId) {
        requireFeature("promotions", businessId);
        return promotions.resume(businessId, promotionId);
    }

    /** What this salon has bought, and what each one returned. */
    @GrowthIdsOut.Out(PublicIdKind.SALON_PROMOTION)
    @GetMapping("/history")
    public List<Map<String, Object>> history(@PathVariable long businessId) {
        return promotions.history(businessId);
    }

    /** The daily chart behind one promotion — the thing the salon actually paid to see. */
    @GrowthIdsOut.Out(PublicIdKind.SALON_PROMOTION)
    @GetMapping("/{promotionId}/daily")
    public List<Map<String, Object>> daily(@PathVariable long businessId,
                                           @PathVariable @IdOf(PublicIdKind.SALON_PROMOTION) long promotionId) {
        return promotions.daily(businessId, promotionId);
    }

    /** The package chosen from the quote (its public UUID). */
    public record BuyRequest(java.util.UUID packageId) {}

    /** Both URLs are allow-list checked before Stripe is given them. */
    public record CheckoutRequest(String successUrl, String cancelUrl) {}
}
