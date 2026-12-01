package com.booksy.booking.controller;

import java.math.BigDecimal;
import java.util.Map;

import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import com.booksy.booking.service.PaymentService;
import com.booksy.booking.service.PaymentWebhookService;
import com.booksy.booking.service.RefundService;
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

    /** Admin switches (feature_flags) and the online-payment switch: closed = 403, shown as "Tezliklə". */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.booksy.platform.features.OnlinePaymentsGate onlinePayments;


    private void requireOnlinePayments() {
        if (onlinePayments == null || !onlinePayments.isLive()) {
            throw com.booksy.platform.features.OnlinePaymentsGate.disabled();
        }
    }

    private final PaymentService paymentService;
    private final PaymentWebhookService paymentWebhook;
    private final RefundService refundService;
    private final RedirectUrlValidator redirectUrls;
    private final com.booksy.booking.api.BookingRefs bookingRefs;

    @PostMapping("/checkout/{bookingId}")
    public Map<String, String> createCheckout(
            @PathVariable("bookingId") String bookingRef,
            @RequestParam(required = false) String successUrl,
            @RequestParam(required = false) String cancelUrl) {
        requireOnlinePayments();
        // #39: never hand a caller-supplied redirect target to Stripe unchecked.
        return paymentWebhook.createCheckout(bookingRefs.resolve(bookingRef),
                redirectUrls.sanitize(successUrl), redirectUrls.sanitize(cancelUrl));
    }

    /**
     * #238: refund a paid booking. Body is optional — {@code {"amount": 12.50, "reason": "..."}};
     * omit {@code amount} for a full refund of the booking price. Tenant-scoped by the
     * {@code /api/payments/refund} → {@code appointments} mapping in tenant.mappings.
     */
    @PostMapping("/refund/{bookingId}")
    public Map<String, Object> refund(@PathVariable("bookingId") String bookingRef,
                                      @RequestBody(required = false) RefundRequest body) {
        BigDecimal amount = body != null ? body.amount() : null;
        String reason = body != null ? body.reason() : null;
        return refundService.refundBooking(bookingRefs.resolve(bookingRef), amount, reason);
    }

    public record RefundRequest(BigDecimal amount, String reason) {}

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
