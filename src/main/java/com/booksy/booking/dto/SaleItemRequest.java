package com.booksy.booking.dto;

import java.math.BigDecimal;

import jakarta.validation.constraints.Size;

/**
 * #72: one line item of a manual sale. Money/quantity values are still funnelled
 * through {@code MoneyUtils} / a clamp in {@code SalesService}, so an omitted field
 * behaves exactly as the old raw-map path (null → 0 / null).
 */
public record SaleItemRequest(
        @com.booksy.platform.ids.api.IdOf(com.booksy.platform.ids.api.PublicIdKind.SERVICE) Integer serviceId,
        @Size(max = 255) String serviceName,
        @Size(max = 50) String serviceType,
        Integer quantity,
        BigDecimal unitPrice,
        @Size(max = 50) String duration,
        String notes,
        // A PRODUCT line names the shelf item here (the hub sends productId, never a serviceId).
        // serviceId is a SERVICE-kind public id, so a product id there is rejected as 404.
        @com.booksy.platform.ids.api.IdOf(com.booksy.platform.ids.api.PublicIdKind.PRODUCT) Integer productId
) {
    public SaleItemRequest(Integer serviceId, String serviceName, String serviceType, Integer quantity,
                           BigDecimal unitPrice, String duration, String notes) {
        this(serviceId, serviceName, serviceType, quantity, unitPrice, duration, notes, null);
    }

    /** The catalogue id this line carries: the product for a PRODUCT line, else the service. */
    public Integer catalogId() {
        return "PRODUCT".equalsIgnoreCase(serviceType) && productId != null ? productId : serviceId;
    }
}
