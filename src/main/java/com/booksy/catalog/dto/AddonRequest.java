package com.booksy.catalog.dto;

import java.math.BigDecimal;

import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

/**
 * #143: typed, validated body for addon create/update — replaces the raw
 * {@code Map<String,Object>} that allowed malformed values (500s) and mass
 * assignment. On update a null field means "leave unchanged"; createAddon
 * enforces that {@code name} is present.
 *
 * <p>#272: {@code duration} (minutes) — added, along with {@code price}, to the
 * appointment when this addon is selected at booking time.
 */
public record AddonRequest(
        @Size(max = 255) String name,
        String description,
        @PositiveOrZero(message = "Addon price cannot be negative") BigDecimal price,
        String priceType,
        @PositiveOrZero(message = "Addon duration cannot be negative") Integer duration,
        @Pattern(regexp = "^#[0-9A-Fa-f]{6}$", message = "color must be a #RRGGBB hex value") String color,
        Boolean isActive,
        Boolean isVisible
) {}
