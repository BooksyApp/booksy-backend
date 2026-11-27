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
        boolean requireConfirmation,
        /** Start-time step for online booking, one of 5/10/15/20/25/30 (default 15). */
        int slotIntervalMinutes) {

    public BusinessSettingsDto(long businessId, String logoUrl, String primaryColor, String bookingPageSlug,
            int minLeadTimeMinutes, int maxAdvanceDays, boolean allowOnlineBooking, boolean requireConfirmation) {
        this(businessId, logoUrl, primaryColor, bookingPageSlug, minLeadTimeMinutes, maxAdvanceDays,
                allowOnlineBooking, requireConfirmation, 15);
    }
}
