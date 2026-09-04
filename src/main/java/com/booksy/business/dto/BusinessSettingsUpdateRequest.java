package com.booksy.business.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

/** #292: every field optional — null leaves that setting unchanged (COALESCE update). */
public record BusinessSettingsUpdateRequest(
        @Size(max = 500) String logoUrl,
        @Pattern(regexp = "^#[0-9A-Fa-f]{6}$", message = "primaryColor must be a #RRGGBB hex value") String primaryColor,
        @Size(max = 80) @Pattern(regexp = "^[a-z0-9-]+$", message = "bookingPageSlug must be lowercase letters, digits and dashes")
        String bookingPageSlug,
        @PositiveOrZero Integer minLeadTimeMinutes,
        @PositiveOrZero @Max(3650) Integer maxAdvanceDays,
        Boolean allowOnlineBooking,
        Boolean requireConfirmation) {}
