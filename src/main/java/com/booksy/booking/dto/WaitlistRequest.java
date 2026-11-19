package com.booksy.booking.dto;

import java.time.LocalDate;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record WaitlistRequest(
        @NotNull @com.booksy.platform.ids.api.IdOf(com.booksy.platform.ids.api.PublicIdKind.BUSINESS) Long businessId,
        @com.booksy.platform.ids.api.IdOf(com.booksy.platform.ids.api.PublicIdKind.STAFF) Long staffId,
        @NotNull @com.booksy.platform.ids.api.IdOf(com.booksy.platform.ids.api.PublicIdKind.SERVICE) Long serviceId,
        @Size(max = 255) String clientName,
        String clientPhone,
        @NotNull LocalDate preferredDate,
        String locale,   // #306: optional; null/unsupported normalizes to "en"
        java.time.LocalTime preferredStartTime,   // optional time window the client can come in
        java.time.LocalTime preferredEndTime,
        java.time.LocalTime preferredTime         // optional: the exact time the customer tried to book
) {
    /** The original shape: date only, no time window. */
    public WaitlistRequest(Long businessId, Long staffId, Long serviceId, String clientName,
                           String clientPhone, LocalDate preferredDate, String locale) {
        this(businessId, staffId, serviceId, clientName, clientPhone, preferredDate, locale, null, null, null);
    }
}
