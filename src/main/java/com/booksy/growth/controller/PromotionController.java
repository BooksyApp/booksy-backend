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

    private final PromotionService promotions;

    /**
     * The price, the period, and whether there is a place left to sell.
     *
     * <p>Read before showing the buy button: a salon told the price and then refused at
     * checkout because the country is sold out has been wasted twice.
     */
    @GetMapping
    public Map<String, Object> availability(@PathVariable long businessId) {
        return promotions.availability(businessId);
    }

    /**
     * Reserve a placement.
     *
     * <p>Returns it PENDING with the amount to charge. Placement does not begin until the
     * money is confirmed — a declined card must not buy a week at the top of the list.
     */
    @PostMapping
    public Map<String, Object> buy(@PathVariable long businessId,
                                   java.security.Principal principal) {
        return promotions.buy(businessId, principal == null ? null : principal.getName());
    }

    /**
     * Confirm payment and start the placement.
     *
     * <p>Separate from {@code buy} because the charge happens between the two, and because
     * a payment that is retried must not reserve a second slot.
     */
    @PostMapping("/{promotionId}/activate")
    public Map<String, Object> activate(@PathVariable long businessId,
                                        @PathVariable long promotionId,
                                        @RequestBody(required = false) ActivateRequest body) {
        promotions.activate(promotionId, body == null ? null : body.paymentIntentId());
        return promotions.availability(businessId);
    }

    /** What this salon has bought, and what each one returned. */
    @GetMapping("/history")
    public List<Map<String, Object>> history(@PathVariable long businessId) {
        return promotions.history(businessId);
    }

    /** The daily chart behind one promotion — the thing the salon actually paid to see. */
    @GetMapping("/{promotionId}/daily")
    public List<Map<String, Object>> daily(@PathVariable long businessId,
                                           @PathVariable long promotionId) {
        return promotions.daily(businessId, promotionId);
    }

    public record ActivateRequest(String paymentIntentId) {}
}
