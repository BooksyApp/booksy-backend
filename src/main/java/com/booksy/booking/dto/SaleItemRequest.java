package com.booksy.booking.dto;

import jakarta.validation.constraints.Size;

import java.math.BigDecimal;

/**
 * #72: one line item of a manual sale. Money/quantity values are still funnelled
 * through {@code MoneyUtils} / a clamp in {@code SalesService}, so an omitted field
 * behaves exactly as the old raw-map path (null → 0 / null).
 */
public record SaleItemRequest(
        Integer serviceId,
        @Size(max = 255) String serviceName,
        @Size(max = 50) String serviceType,
        Integer quantity,
        BigDecimal unitPrice,
        @Size(max = 50) String duration,
        String notes
) {}
