package com.booksy.business.dto;

/** #292: branding + booking-rule settings for a business. */
public record BusinessSettingsDto(
        long businessId,
        String logoUrl,
        String primaryColor,
        String bookingPageSlug,
        int minLeadTimeMinutes,
        int maxAdvanceDays,
        boolean allowOnlineBooking,
        boolean requireConfirmation) {}
