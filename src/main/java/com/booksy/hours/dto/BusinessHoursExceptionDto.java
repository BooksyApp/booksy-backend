package com.booksy.hours.dto;

import java.time.LocalDate;
import java.time.LocalTime;

import jakarta.validation.constraints.NotNull;

/**
 * #257: request/response shape for a business-hours exception (holiday closure, or a
 * single custom-hours day). {@code openTime}/{@code closeTime} are required exactly
 * when {@code closed} is false — validated in the service, not here, since the rule
 * spans two fields.
 */
public record BusinessHoursExceptionDto(
        Long id,
        @NotNull @com.booksy.platform.ids.api.IdOf(com.booksy.platform.ids.api.PublicIdKind.BUSINESS) Long businessId,
        @NotNull LocalDate startDate,
        @NotNull LocalDate endDate,
        boolean closed,
        LocalTime openTime,
        LocalTime closeTime,
        String notes
) {}
