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
        @jakarta.validation.Valid @jakarta.validation.constraints.Size(max = 10) List<BookingAnswer> answers,
        /**
         * The customer chose "any" and {@code staffId} is the master the slot list assigned (sent so the booking
         * is exactly the slot that was shown). Stored as auto-assigned; if that master is taken meanwhile, the
         * planner may pick another one instead of refusing the time. Optional, absent = a master the customer picked.
         */
        Boolean staffAutoAssigned) {
    public CartBookingItemRequest(Long serviceId, Integer staffId, List<Long> addonIds) {
        this(serviceId, staffId, addonIds, null, null);
    }

    public CartBookingItemRequest(Long serviceId, Integer staffId, List<Long> addonIds, List<BookingAnswer> answers) {
        this(serviceId, staffId, addonIds, answers, null);
    }
}
