package com.booksy.growth.dto;

import java.math.BigDecimal;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

/** #301: define a prepaid session package. */
public record ServicePackageRequest(
        @NotBlank @Size(max = 255) String name,
        Object serviceId,   // number or public UUID, resolved by the controller
        @NotNull @Positive Integer sessionsTotal,
        @NotNull @PositiveOrZero BigDecimal price,
        Boolean active
) {}
