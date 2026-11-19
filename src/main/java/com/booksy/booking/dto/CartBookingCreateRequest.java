package com.booksy.booking.dto;

import java.util.List;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

/**
 * #281: body for {@code POST /api/customer/bookings/cart} — several services in one
 * visit, scheduled back-to-back (item 2 starts when item 1 ends, etc). Product
 * decision (v1 scope): all-or-nothing — if any item can't be scheduled, the whole
 * visit is rolled back and the request fails, naming which item and why. No partial
 * visit, no whole-visit cancel/reschedule yet.
 */
public record CartBookingCreateRequest(
        @NotNull(message = "businessId is required") @Positive(message = "businessId must be a positive integer") @com.booksy.platform.ids.api.IdOf(com.booksy.platform.ids.api.PublicIdKind.BUSINESS) Long businessId,
        @Size(max = 255) String clientName,
        String appointmentDate,
        String startTime,   // the FIRST item's start; later items chain from each other's endTime
        String locale,
        @NotEmpty(message = "at least one item is required") @Valid List<CartBookingItemRequest> items,
        /** Carried onto every item in the basket: one visit, one note, one way of paying. */
        @Size(max = 1000) String notes,
        @Size(max = 16) String paymentPreference,
        @Size(max = 32) String giftCardCode,
        /** UX-2: see CustomerBookingCreateRequest. One hold covers the whole visit. */
        @Size(max = 64) String holdId,
        @Size(max = 64) String holderKey,
        @Size(max = 32) String source,  // R02: see CustomerBookingCreateRequest.source
        /** FG-W3-02: one address for the visit; required when any service in the basket is mobile. */
        @Size(max = 500) String clientAddress) {

    public CartBookingCreateRequest(Long businessId, String clientName, String appointmentDate, String startTime,
            String locale, List<CartBookingItemRequest> items, String notes, String paymentPreference,
            String giftCardCode, String holdId, String holderKey) {
        this(businessId, clientName, appointmentDate, startTime, locale, items, notes, paymentPreference,
                giftCardCode, holdId, holderKey, null, null);
    }
}
