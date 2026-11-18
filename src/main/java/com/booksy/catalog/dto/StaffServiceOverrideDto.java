package com.booksy.catalog.dto;

import java.math.BigDecimal;

import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;

import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.PublicIdKind;

/** FG-W2-02: one staff member's own price / duration for a service; null = the service's own. */
public record StaffServiceOverrideDto(
    @IdOf(PublicIdKind.STAFF) Long staffId,
    @PositiveOrZero(message = "price cannot be negative") BigDecimal price,
    @Positive(message = "durationMinutes must be positive") Integer durationMinutes
) {}
