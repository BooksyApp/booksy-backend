package com.booksy.subscription.controller;

import java.util.Map;

import jakarta.validation.Valid;

import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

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
