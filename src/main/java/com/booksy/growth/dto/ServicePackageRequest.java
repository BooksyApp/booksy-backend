package com.booksy.growth.dto;

import java.math.BigDecimal;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.PublicIdKind;

/** #301: define a prepaid session package. */
public record ServicePackageRequest(
        @NotBlank @Size(max = 255) String name,
        @Positive @IdOf(PublicIdKind.SERVICE) Long serviceId,
        @NotNull @Positive Integer sessionsTotal,
        @NotNull @PositiveOrZero BigDecimal price,
        Boolean active,
        @Size(max = 500) String description,
        @Positive Integer validDays
) {
    public ServicePackageRequest(String name, Long serviceId, Integer sessionsTotal, BigDecimal price, Boolean active) {
        this(name, serviceId, sessionsTotal, price, active, null, null);
    }
}
