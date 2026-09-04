package com.booksy.catalog.dto;

import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;

/**
 * #143: typed, validated body for addon create/update — replaces the raw
 * {@code Map<String,Object>} that allowed malformed values (500s) and mass
 * assignment. On update a null field means "leave unchanged"; createAddon
 * enforces that {@code name} is present.
 */
public record AddonRequest(
        @Size(max = 255) String name,
        String description,
        @PositiveOrZero(message = "Addon price cannot be negative") BigDecimal price,
        String priceType,
        @Pattern(regexp = "^#[0-9A-Fa-f]{6}$", message = "color must be a #RRGGBB hex value") String color,
        Boolean isActive,
        Boolean isVisible
) {}
