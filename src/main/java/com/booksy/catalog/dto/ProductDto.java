package com.booksy.catalog.dto;

import java.math.BigDecimal;

public record ProductDto(
        Long id,
        Long businessId,
        String name,
        String sku,
        BigDecimal price,
        int quantityOnHand,
        int lowStockThreshold,
        boolean isActive,
        boolean lowStock
) {}
