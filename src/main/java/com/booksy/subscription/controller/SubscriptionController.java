package com.booksy.subscription.controller;

import java.util.List;
import java.util.Map;

import jakarta.validation.Valid;

import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import com.booksy.platform.ids.api.IdsOut;
import com.booksy.platform.ids.api.PublicIdKind;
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
@IdsOut(PublicIdKind.BUSINESS)
public class SubscriptionController {

    private final SubscriptionService subscriptionService;
    private final SubscriptionWebhookService subscriptionWebhook;
    private final StripeBillingProperties billing;   // salon-hub #42
    private final com.booksy.platform.web.RedirectUrlValidator redirectUrls;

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

    @GetMapping("/api/businesses/{businessId}/subscription")
    public SubscriptionStatusDto getStatus(@PathVariable Long businessId) {
        return subscriptionService.getStatus(businessId);
    }

    @PostMapping("/api/businesses/{businessId}/subscription/checkout")
    public Map<String, String> createCheckout(
            @PathVariable Long businessId, @Valid @RequestBody SubscriptionCheckoutRequest body,
            @RequestParam(required = false) String customerEmail) {
        String url = subscriptionService.createCheckoutSession(
                businessId, body.planKey(), customerEmail,
                redirectUrls.sanitizeForHub(body.successUrl()), redirectUrls.sanitizeForHub(body.cancelUrl()));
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
