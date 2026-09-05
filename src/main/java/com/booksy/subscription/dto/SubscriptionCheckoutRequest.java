package com.booksy.subscription.dto;

import jakarta.validation.constraints.NotBlank;

/** #295: body for {@code POST /api/businesses/{businessId}/subscription/checkout}. */
public record SubscriptionCheckoutRequest(
        @NotBlank(message = "planKey is required") String planKey,
        String successUrl,
        String cancelUrl) {}
