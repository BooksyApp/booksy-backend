package com.booksy.subscription.dto;

import java.time.LocalDateTime;

/** Legacy status shape kept for the older hub call; the billing overview carries the full picture. */
public record SubscriptionStatusDto(Long businessId, String planKey, String status, LocalDateTime currentPeriodEnd) {

    public static SubscriptionStatusDto none(Long businessId) {
        return new SubscriptionStatusDto(businessId, null, "NONE", null);
    }
}
