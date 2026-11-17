package com.booksy.booking.dto;

import java.util.List;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

/** #281: one service within a {@link CartBookingCreateRequest} — staff is selectable
 * per item (a real visit often uses different specialists), null/&lt;=0 means
 * "no preference" (auto-assign), same convention as a single booking. */
public record CartBookingItemRequest(
        @NotNull(message = "serviceId is required") @Positive(message = "serviceId must be a positive integer") @com.booksy.platform.ids.api.IdOf(com.booksy.platform.ids.api.PublicIdKind.SERVICE) Long serviceId,
        @com.booksy.platform.ids.api.IdOf(com.booksy.platform.ids.api.PublicIdKind.STAFF) Integer staffId,
        @com.booksy.platform.ids.api.IdOf(com.booksy.platform.ids.api.PublicIdKind.ADDON) List<Long> addonIds,
        /** Answers to this service's questions. */
        @jakarta.validation.Valid @jakarta.validation.constraints.Size(max = 10) List<BookingAnswer> answers) {
    public CartBookingItemRequest(Long serviceId, Integer staffId, List<Long> addonIds) {
        this(serviceId, staffId, addonIds, null);
    }
}
