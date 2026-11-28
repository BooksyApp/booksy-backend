package com.booksy.booking.dto;

import java.util.List;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

/** Bodies of the multi-service basket endpoints. Items reuse {@link CartBookingItemRequest} (serviceId, staffId; addons are not planned). */
public final class BasketRequests {
    private BasketRequests() {}

    /** POST /api/public/studios/{studioId}/basket/slots */
    public record Slots(
            @NotBlank String date,
            @NotEmpty @Size(max = 6) @Valid List<CartBookingItemRequest> items,
            @Size(max = 64) String holderKey,
            // m-12: public id of any booking of the visit being rescheduled; its rows count as free. Optional.
            @Size(max = 64) String excludeBookingId) {}

    /** POST /api/public/studios/{studioId}/basket/slots/range: {@code days} (1..31) consecutive dates from {@code from}. */
    public record SlotsRange(
            @NotBlank String from,
            @jakarta.validation.constraints.Min(1) @jakarta.validation.constraints.Max(31) int days,
            @NotEmpty @Size(max = 6) @Valid List<CartBookingItemRequest> items,
            @Size(max = 64) String holderKey,
            @Size(max = 64) String excludeBookingId) {}

    /** POST /api/customer/bookings/basket */
    public record Book(
            @NotNull @Positive @com.booksy.platform.ids.api.IdOf(com.booksy.platform.ids.api.PublicIdKind.BUSINESS) Long businessId,
            @Size(max = 255) String clientName,
            @NotBlank String appointmentDate,
            @NotBlank String startTime,
            String locale,
            @NotEmpty @Size(max = 6) @Valid List<CartBookingItemRequest> items,
            @Size(max = 1000) String notes,
            @Size(max = 16) String paymentPreference,
            @Size(max = 32) String giftCardCode,
            @Size(max = 64) String holderKey,
            @Size(max = 32) String source,
            @Size(max = 500) String clientAddress) {}

    /** POST /api/public/studios/{studioId}/basket/holds: hold the chosen chain for five minutes. */
    public record Hold(
            @NotBlank String date,
            @NotBlank String startTime,
            @NotEmpty @Size(max = 6) @Valid List<CartBookingItemRequest> items,
            @NotBlank @Size(max = 64) String holderKey) {}

    /** Move a whole visit: customer (POST /api/customer/bookings/visit/{visitId}/reschedule) or salon (PUT /api/bookings/visit/{visitId}/reschedule, businessId required). */
    public record Move(
            @com.booksy.platform.ids.api.IdOf(com.booksy.platform.ids.api.PublicIdKind.BUSINESS) Long businessId,
            @NotBlank String appointmentDate,
            @NotBlank String startTime) {}
}
