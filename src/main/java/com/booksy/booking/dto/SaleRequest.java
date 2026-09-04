package com.booksy.booking.dto;

import java.math.BigDecimal;
import java.util.List;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Size;

/**
 * #72: typed body for {@code POST /api/sales}, replacing the raw
 * {@code Map<String,Object>}. Field names match the old JSON keys 1:1. Optional
 * fields stay optional — {@code SalesService} runs the same {@code MoneyUtils}
 * null/scale handling and the same subtotal / discount / split validations as
 * before. The one behavioural nuance: a non-numeric money *string*
 * (e.g. {@code "unitPrice":"abc"}) is now a 400 at deserialization instead of a
 * silent 0.
 */
public record SaleRequest(
        Integer businessId,
        Integer staffId,
        Integer clientId,
        Long appointmentId,
        @Size(max = 255) String clientName,
        @Size(max = 50) String clientPhone,
        @Size(max = 255) String clientEmail,
        String saleDate,
        String saleTime,
        BigDecimal subtotal,
        BigDecimal discountAmount,
        BigDecimal discountPercent,
        BigDecimal tipAmount,
        BigDecimal tipPercent,
        BigDecimal paymentAmount,
        BigDecimal changeAmount,
        BigDecimal splitCashAmount,
        BigDecimal splitCardAmount,
        @Size(max = 50) String paymentMethod,
        String notes,
        @Valid List<SaleItemRequest> items
) {}
