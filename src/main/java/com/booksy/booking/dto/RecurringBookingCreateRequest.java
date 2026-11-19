package com.booksy.booking.dto;

import java.util.List;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

/**
 * #278: body for {@code POST /api/customer/bookings/recurring}. Mirrors
 * {@link CustomerBookingCreateRequest} (the first occurrence's businessId/serviceId/
 * staffId/etc apply to every occurrence generated) plus the recurrence itself.
 *
 * <p>v1 scope (product decision): WEEKLY or BIWEEKLY only, a fixed 12 occurrences per
 * series — no client-chosen end date/count, no MONTHLY, no whole-series reschedule.
 */
public record RecurringBookingCreateRequest(
        @NotNull(message = "businessId is required") @Positive(message = "businessId must be a positive integer") @com.booksy.platform.ids.api.IdOf(com.booksy.platform.ids.api.PublicIdKind.BUSINESS) Long businessId,
        @NotNull(message = "serviceId is required") @Positive(message = "serviceId must be a positive integer") @com.booksy.platform.ids.api.IdOf(com.booksy.platform.ids.api.PublicIdKind.SERVICE) Long serviceId,
        @com.booksy.platform.ids.api.IdOf(com.booksy.platform.ids.api.PublicIdKind.STAFF) Integer staffId,
        @Size(max = 255) String clientName,
        String appointmentDate,   // the FIRST occurrence's date; later ones step from it
        String startTime,
        String endTime,
        @com.booksy.platform.ids.api.IdOf(com.booksy.platform.ids.api.PublicIdKind.ADDON) List<Long> addonIds,
        String locale,
        @NotNull(message = "recurrence is required") @Pattern(regexp = "WEEKLY|BIWEEKLY", message = "recurrence must be WEEKLY or BIWEEKLY") String recurrence,
        /** Carried onto every occurrence: one decision, taken once, for the whole series. */
        @Size(max = 1000) String notes,
        @Size(max = 16) String paymentPreference,
        @Size(max = 32) String giftCardCode,
        @Size(max = 32) String source,  // R02: see CustomerBookingCreateRequest.source
        /** FG-W3-02: where a mobile (at-home) service is delivered; required when the service is mobile. */
        @Size(max = 500) String clientAddress) {

    public RecurringBookingCreateRequest(Long businessId, Long serviceId, Integer staffId, String clientName,
            String appointmentDate, String startTime, String endTime, List<Long> addonIds, String locale,
            String recurrence, String notes, String paymentPreference, String giftCardCode) {
        this(businessId, serviceId, staffId, clientName, appointmentDate, startTime, endTime, addonIds, locale,
                recurrence, notes, paymentPreference, giftCardCode, null, null);
    }
}
