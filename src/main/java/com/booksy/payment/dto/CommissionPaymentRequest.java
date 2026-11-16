package com.booksy.payment.dto;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

/**
 * #17 (salon-hub): typed body for {@code POST /api/payments} — records that a business
 * paid a staff member some amount (a payroll/commission payout), optionally settling
 * specific {@code commissions} rows (marks them PAID and links {@code payment_id}).
 */
public record CommissionPaymentRequest(
        @NotNull @com.fasterxml.jackson.databind.annotation.JsonDeserialize(using = com.booksy.payment.IdOfJson.class) @com.booksy.platform.ids.api.IdOf(com.booksy.platform.ids.api.PublicIdKind.BUSINESS) Long businessId,
        @NotNull @com.fasterxml.jackson.databind.annotation.JsonDeserialize(using = com.booksy.payment.IdOfJson.class) @com.booksy.platform.ids.api.IdOf(com.booksy.platform.ids.api.PublicIdKind.STAFF) Long staffId,
        @NotNull @Positive BigDecimal amount,
        @Size(max = 20) String method,
        LocalDate paymentDate,
        LocalDate periodStart,
        LocalDate periodEnd,
        @com.fasterxml.jackson.databind.annotation.JsonDeserialize(contentUsing = com.booksy.payment.IdOfJson.class) @com.booksy.platform.ids.api.IdOf(com.booksy.platform.ids.api.PublicIdKind.COMMISSION) List<Long> commissionIds,
        @Size(max = 100) String referenceNumber,
        @Size(max = 2000) String notes
) {}
