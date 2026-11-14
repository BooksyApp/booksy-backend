package com.booksy.subscription.controller;

import java.util.List;
import java.util.Map;

import jakarta.validation.Valid;

import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import com.booksy.subscription.config.StripeBillingProperties;
import com.booksy.subscription.dto.SubscriptionCheckoutRequest;
import com.booksy.subscription.dto.SubscriptionStatusDto;
import com.booksy.subscription.service.SubscriptionService;
import com.booksy.subscription.service.SubscriptionWebhookService;

/**
 * #295: platform subscription/billing HTTP surface — a business owner's checkout +
 * status, and the (public, signature-verified) Stripe webhook. Distinct from
 * {@code com.booksy.booking.controller.PaymentController}, which handles a customer's
 * one-off payment to a business.
 */
@RestController
@RequiredArgsConstructor
public class SubscriptionController {

    private final SubscriptionService subscriptionService;
    private final SubscriptionWebhookService subscriptionWebhook;
    private final StripeBillingProperties billing;   // salon-hub #42
    private final com.booksy.subscription.service.PlanService plans;
    private final com.booksy.subscription.service.FoundingService founding;

    /**
     * salon-hub #42: the plan keys live in configuration (stripe.billing.plans maps a key
     * to a Stripe Price ID) and the client had no way to learn them. Without this the
     * manager app would have to hardcode a plan list and hope it matched the server —
     * the same invented-data problem as everywhere else in this backlog.
     */
    @GetMapping("/api/subscriptions/plans")
    public List<String> plans() {
        return List.copyOf(billing.getPlans().keySet());
    }

    /**
     * Plan, prices in the salon's country, which gated features are unlocked, and the
     * founding-offer state. Readable by the whole team: the hub needs it to show locks.
     */
    @GetMapping("/api/businesses/{businessId}/plan")
    public Map<String, Object> plan(@PathVariable Long businessId) {
        Map<String, Object> out = new java.util.LinkedHashMap<>(plans.overview(businessId));
        out.put("founding", founding.statusFor(businessId));
        return out;
    }

    /** Public price list for a country (the marketing site and the sign-up wizard). */
    @GetMapping("/api/subscriptions/catalog")
    public List<Map<String, Object>> catalog(@RequestParam(required = false) String country) {
        return plans.catalog(country == null ? null : country.toUpperCase());
    }

    @GetMapping("/api/businesses/{businessId}/subscription")
    public SubscriptionStatusDto getStatus(@PathVariable Long businessId) {
        return subscriptionService.getStatus(businessId);
    }

    @PostMapping("/api/businesses/{businessId}/subscription/checkout")
    public Map<String, String> createCheckout(
            @PathVariable Long businessId, @Valid @RequestBody SubscriptionCheckoutRequest body,
            @RequestParam(required = false) String customerEmail) {
        String url = subscriptionService.createCheckoutSession(
                businessId, body.planKey(), customerEmail, body.successUrl(), body.cancelUrl());
        return Map.of("checkoutUrl", url);
    }

    @PostMapping("/api/subscriptions/webhook")
    public ResponseEntity<String> handleWebhook(
            @RequestBody String payload,
            @RequestHeader(value = "Stripe-Signature", required = false) String sigHeader) {
        if (!subscriptionWebhook.verifyWebhookEvent(payload, sigHeader)) {
            return ResponseEntity.status(400).body("Invalid signature");
        }
        return ResponseEntity.ok(subscriptionWebhook.process(payload));
    }
}
