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

    public PaymentConfirmationController(PaymentConfirmationService payments) {
        this.payments = payments;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Object> confirmPayment(
            @RequestBody Map<String, Object> body,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKeyHeader) {
        return payments.confirmPayment(body, idempotencyKeyHeader);
    }
}
