package com.booksy.booking.controller;

import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import com.booksy.booking.service.PaymentConfirmationService;

/**
 * Payment confirmation endpoint — processes a payment and creates a sale record.
 *
 * POST /api/payment-confirmation
 *
 * Replaces the payment-service for the core "confirm payment" flow in the admin
 * dashboard (SalesPage): it creates a sale and, when an {@code appointmentId} is
 * given, marks that appointment PAID. #72: the logic lives in
 * {@link PaymentConfirmationService}.
 */
@RestController
@RequestMapping("/api/payment-confirmation")
public class PaymentConfirmationController {

    private final PaymentConfirmationService payments;
    private final com.booksy.platform.ids.api.PublicIds publicIds;

    /** Unit tests: numeric ids only. */
    public PaymentConfirmationController(PaymentConfirmationService payments) {
        this(payments, null);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public PaymentConfirmationController(PaymentConfirmationService payments,
            com.booksy.platform.ids.api.PublicIds publicIds) {
        this.payments = payments;
        this.publicIds = publicIds;
    }

    /** UUID phase 2: the till sends public ids (staff, client, appointment, lines, tips); the service keeps numbers. */
    @com.booksy.platform.ids.api.IdsOut(com.booksy.platform.ids.api.PublicIdKind.SALE)
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Object> confirmPayment(
            @RequestBody Map<String, Object> body,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKeyHeader) {
        return payments.confirmPayment(
                publicIds == null ? body : com.booksy.platform.ids.api.InboundIds.normalize(publicIds, body, Map.of(),
                        java.util.Set.of("appointmentId", "appointmentIds", "bookingId")),
                idempotencyKeyHeader);
    }
}
