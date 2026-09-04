package com.booksy.booking.controller;

import java.util.Map;

import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import com.booksy.booking.service.PaymentService;
import com.booksy.booking.service.PaymentWebhookService;
import com.booksy.platform.web.RedirectUrlValidator;

/**
 * Stripe checkout + webhook HTTP surface. #72: the DB work lives in
 * {@link PaymentWebhookService}; this class only maps HTTP — signature check,
 * redirect-URL sanitisation, status codes.
 */
@RestController
@RequestMapping("/api/payments")
@RequiredArgsConstructor
public class PaymentController {

    private final PaymentService paymentService;
    private final PaymentWebhookService paymentWebhook;
    private final RedirectUrlValidator redirectUrls;

    @PostMapping("/checkout/{bookingId}")
    public Map<String, String> createCheckout(
            @PathVariable long bookingId,
            @RequestParam(defaultValue = "http://localhost:5173/calendar") String successUrl,
            @RequestParam(defaultValue = "http://localhost:5173/calendar") String cancelUrl) {
        // #39: never hand a caller-supplied redirect target to Stripe unchecked.
        return paymentWebhook.createCheckout(bookingId,
                redirectUrls.sanitize(successUrl), redirectUrls.sanitize(cancelUrl));
    }

    @PostMapping("/webhook")
    public ResponseEntity<String> handleWebhook(
            @RequestBody String payload,
            @RequestHeader(value = "Stripe-Signature", required = false) String sigHeader) {
        if (!paymentService.verifyWebhookEvent(payload, sigHeader)) {
            return ResponseEntity.status(400).body("Invalid signature");
        }
        return ResponseEntity.ok(paymentWebhook.process(payload));
    }
}
