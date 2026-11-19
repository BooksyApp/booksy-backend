package com.booksy.booking.dto;

import java.util.List;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

/**
 * FG-W3-01: body for {@code POST /api/customer/bookings/package}. Which specialist does which step
 * and when is decided on the server from the package and the salon's calendar; the client only
 * names the package, the start and how many people. Nothing about price or staff is trusted.
 */
public record PackageBookingCreateRequest(
        @NotNull(message = "businessId is required") @Positive @com.booksy.platform.ids.api.IdOf(com.booksy.platform.ids.api.PublicIdKind.BUSINESS) Long businessId,
        @NotNull(message = "serviceId is required") @Positive @com.booksy.platform.ids.api.IdOf(com.booksy.platform.ids.api.PublicIdKind.SERVICE) Long serviceId,
        @Min(1) @Max(6) Integer partySize,
        /** One name per person after the first (the booker is person 1); blank entries are fine. */
        @Size(max = 5) List<@Size(max = 120) String> guestNames,
        @Size(max = 255) String clientName,
        @NotBlank String appointmentDate,
        @NotBlank String startTime,
        String locale,
        String depositSuccessUrl,
        String depositCancelUrl,
        @Size(max = 1000) String notes,
        @Size(max = 16) String paymentPreference,
        @Size(max = 32) String giftCardCode,
        @Size(max = 64) String holderKey,
        @Size(max = 32) String source) {
}
