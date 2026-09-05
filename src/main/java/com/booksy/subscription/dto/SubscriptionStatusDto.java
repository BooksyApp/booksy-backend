package com.booksy.subscription.dto;

import java.time.LocalDateTime;

/** #295: {@code status} is "NONE" when a business has never started checkout —
 * distinct from a real Stripe-backed status (TRIALING/ACTIVE/PAST_DUE/CANCELLED). */
public record SubscriptionStatusDto(
        Long businessId, String planKey, String status, LocalDateTime currentPeriodEnd) {

    public static SubscriptionStatusDto none(Long businessId) {
        return new SubscriptionStatusDto(businessId, null, "NONE", null);
    }
}
