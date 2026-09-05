package com.booksy.catalog.dto;

import java.math.BigDecimal;

import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

/** #290: create/update body — a null field on update means "leave unchanged". */
public record ProductRequest(
        @Size(max = 255) String name,
        @Size(max = 100) String sku,
        @PositiveOrZero(message = "Product price cannot be negative") BigDecimal price,
        @PositiveOrZero(message = "Quantity on hand cannot be negative") Integer quantityOnHand,
        @PositiveOrZero(message = "Low stock threshold cannot be negative") Integer lowStockThreshold,
        Boolean isActive
) {}
