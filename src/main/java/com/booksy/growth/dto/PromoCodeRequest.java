package com.booksy.growth.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

/** #303: create a promo code. */
public record PromoCodeRequest(
        @NotBlank @Size(max = 40) String code,
        @NotNull @Pattern(regexp = "(?i)PERCENT|FIXED") String type,
        @NotNull @PositiveOrZero BigDecimal value,
        Integer maxUses,
        LocalDateTime validFrom,
        LocalDateTime validTo,
        Boolean active
) {}
