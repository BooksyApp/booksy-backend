package com.booksy.catalog.dto;

import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.util.List;

/** #147: request-shape validation for service create/update. */
public record ServiceCreateRequest(
    @Positive(message = "businessId must be positive") Long businessId,
    @Positive(message = "categoryId must be positive") Long categoryId,
    @Size(max = 255, message = "name must be at most 255 characters") String name,
    String description,
    @Positive(message = "durationMinutes must be positive") Integer durationMinutes,
    @PositiveOrZero(message = "price cannot be negative") BigDecimal price,
    String serviceType,
    String color,
    String priceType,
    List<Long> staffIds,
    Boolean isVisible,
    Boolean mobileService,
    Boolean virtualAppointment,
    @PositiveOrZero Integer bookingInterval,
    @PositiveOrZero Integer paddingBefore,
    @PositiveOrZero Integer paddingAfter,
    @PositiveOrZero Integer processingDuring,
    @PositiveOrZero Integer processingAfter
) {}
