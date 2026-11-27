package com.booksy.business.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

/** #292: every field optional — null leaves that setting unchanged (COALESCE update). */
public record BusinessSettingsUpdateRequest(
        @Size(max = 500) String logoUrl,
        @Pattern(regexp = "^#[0-9A-Fa-f]{6}$", message = "primaryColor must be a #RRGGBB hex value") String primaryColor,
        @Size(max = 80) @Pattern(regexp = "^[a-z0-9-]+$", message = "bookingPageSlug must be lowercase letters, digits and dashes") String bookingPageSlug,
        @PositiveOrZero Integer minLeadTimeMinutes,
        @PositiveOrZero @Max(3650) Integer maxAdvanceDays,
        Boolean allowOnlineBooking,
        Boolean requireConfirmation,
        /** Optional; one of 5, 10, 15, 20, 25, 30 minutes. */
        @jakarta.validation.constraints.Min(5) @Max(30) Integer slotIntervalMinutes) {

    public BusinessSettingsUpdateRequest(String logoUrl, String primaryColor, String bookingPageSlug,
            Integer minLeadTimeMinutes, Integer maxAdvanceDays, Boolean allowOnlineBooking, Boolean requireConfirmation) {
        this(logoUrl, primaryColor, bookingPageSlug, minLeadTimeMinutes, maxAdvanceDays, allowOnlineBooking,
                requireConfirmation, null);
    }
}
