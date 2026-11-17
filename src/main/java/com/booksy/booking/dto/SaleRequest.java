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
        @com.booksy.platform.ids.api.IdOf(com.booksy.platform.ids.api.PublicIdKind.BUSINESS) Integer businessId,
        @com.booksy.platform.ids.api.IdOf(com.booksy.platform.ids.api.PublicIdKind.STAFF) Integer staffId,
        @com.booksy.platform.ids.api.IdOf(com.booksy.platform.ids.api.PublicIdKind.CLIENT) Integer clientId,
        String appointmentId,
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
        /**
         * The tenders this bill was settled with. splitCashAmount/splitCardAmount could
         * only ever describe one shape of split — half cash, half card — so "60 on a gift
         * card, 40 in notes" had to be rung up as two sales, and "this service is on the
         * membership, that one is paid for" could not be rung up at all.
         *
         * <p>Empty or absent keeps the old behaviour: one tender, named by paymentMethod.
         */
        @Valid List<SalePaymentRequest> payments,
        /** Who each part of the tip belongs to. Absent means the whole tip goes to whoever did the work. */
        @Valid List<SaleTipRequest> tips,
        @Valid List<SaleItemRequest> items,
        /**
         * One visit, one ticket: every appointment (public id) this sale settles. Unioned
         * with {@code appointmentId}, which stays for older clients.
         */
        List<String> appointmentIds
) {

    /** The shape before {@code appointmentIds}; older callers keep compiling and behaving the same. */
    public SaleRequest(Integer businessId, Integer staffId, Integer clientId, String appointmentId,
            String clientName, String clientPhone, String clientEmail, String saleDate, String saleTime,
            BigDecimal subtotal, BigDecimal discountAmount, BigDecimal discountPercent, BigDecimal tipAmount,
            BigDecimal tipPercent, BigDecimal paymentAmount, BigDecimal changeAmount,
            BigDecimal splitCashAmount, BigDecimal splitCardAmount, String paymentMethod, String notes,
            List<SalePaymentRequest> payments, List<SaleTipRequest> tips, List<SaleItemRequest> items) {
        this(businessId, staffId, clientId, appointmentId, clientName, clientPhone, clientEmail, saleDate,
                saleTime, subtotal, discountAmount, discountPercent, tipAmount, tipPercent, paymentAmount,
                changeAmount, splitCashAmount, splitCardAmount, paymentMethod, notes, payments, tips, items,
                null);
    }

    /** One tender against the bill. */
    public record SalePaymentRequest(
            @Size(max = 24) String method,
            BigDecimal amount,
            /** The gift card code, the membership id, the terminal's reference. */
            @Size(max = 64) String reference
    ) {}

    /** A tip, and the person it belongs to. */
    public record SaleTipRequest(
            @com.booksy.platform.ids.api.IdOf(com.booksy.platform.ids.api.PublicIdKind.STAFF) Long staffId,
            BigDecimal amount,
            @Size(max = 20) String method
    ) {}
}
