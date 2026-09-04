package com.booksy.booking.controller;

import com.booksy.booking.service.PaymentService;
import com.booksy.platform.web.RedirectUrlValidator;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.util.Map;

@RestController
@RequestMapping("/api/payments")
@RequiredArgsConstructor
@Slf4j
public class PaymentController {

    private final PaymentService paymentService;
    private final JdbcTemplate jdbcTemplate;
    private final RedirectUrlValidator redirectUrls;

    @PostMapping("/checkout/{bookingId}")
    public Map<String, String> createCheckout(
            @PathVariable long bookingId,
            @RequestParam(defaultValue = "http://localhost:5173/calendar") String successUrl,
            @RequestParam(defaultValue = "http://localhost:5173/calendar") String cancelUrl) {
        // Fetch booking price and client email from DB
        Map<String, Object> booking;
        try {
            booking = jdbcTemplate.queryForMap(
                "SELECT price, client_email, business_id FROM appointments WHERE id = ?", bookingId);
        } catch (Exception ex) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Booking not found: " + bookingId);
        }
        BigDecimal price = (BigDecimal) booking.get("price");
        String email = (String) booking.get("client_email");
        // #215: use the business's own currency, not a hardcoded "usd".
        String currency = "usd";
        Object bizId = booking.get("business_id");
        if (bizId != null) {
            try {
                String c = jdbcTemplate.queryForObject(
                    "SELECT currency FROM businesses WHERE id = ?", String.class, bizId);
                if (c != null && !c.isBlank()) currency = c.toLowerCase();   // Stripe wants lowercase ISO
            } catch (Exception ignored) { /* unknown business — fall back to usd */ }
        }
        if (price == null || price.compareTo(BigDecimal.ZERO) <= 0) {
            return Map.of("checkoutUrl", "no-payment-required", "paymentRequired", "false");  // #136: keep the legacy key, add a flag
        }
        // #39: never hand a caller-supplied redirect target to Stripe unchecked.
        String safeSuccess = redirectUrls.sanitize(successUrl);
        String safeCancel = redirectUrls.sanitize(cancelUrl);
        String url = paymentService.createCheckoutSession(bookingId, price, currency, safeSuccess, safeCancel, email);
        return Map.of("checkoutUrl", url);
    }

    @PostMapping("/webhook")
    @Transactional
    public ResponseEntity<String> handleWebhook(
            @RequestBody String payload,
            @RequestHeader(value = "Stripe-Signature", required = false) String sigHeader) {
        if (!paymentService.verifyWebhookEvent(payload, sigHeader)) {
            return ResponseEntity.status(400).body("Invalid signature");
        }
        try {
            JsonNode root = new ObjectMapper().readTree(payload);
            String eventId = root.path("id").asText("");
            String eventType = root.path("type").asText("");

            // #61: Stripe delivers at-least-once — record the event id first and skip if
            // we have already handled it. ON CONFLICT DO NOTHING → 0 rows means duplicate.
            if (!eventId.isBlank()) {
                int inserted = jdbcTemplate.update(
                        "INSERT INTO stripe_events (event_id, event_type) VALUES (?, ?) ON CONFLICT (event_id) DO NOTHING",
                        eventId, eventType);
                if (inserted == 0) {
                    log.info("Duplicate Stripe event {} ({}) — already processed", eventId, eventType);
                    return ResponseEntity.ok("duplicate");
                }
            }

            if ("checkout.session.completed".equals(eventType)) {
                String bookingIdStr = root.path("data").path("object").path("metadata").path("bookingId").asText(null);
                if (bookingIdStr == null) {
                    bookingIdStr = root.path("data").path("object").path("client_reference_id").asText(null);
                }
                if (bookingIdStr != null && !bookingIdStr.isEmpty()) {
                    long bookingId = Long.parseLong(bookingIdStr);
                    int rows = jdbcTemplate.update(
                        "UPDATE appointments SET payment_status = 'PAID', updated_at = NOW() WHERE id = ?",
                        bookingId);
                    if (rows == 0) {
                        // Unknown booking — nothing we can do; don't make Stripe retry forever.
                        log.warn("Stripe webhook {} references unknown booking {}", eventId, bookingId);
                    } else {
                        log.info("Marked booking {} as PAID via Stripe webhook {}", bookingId, eventId);
                    }
                }
            }
            // 200 only after the DB work has committed.
            return ResponseEntity.ok("received");
        } catch (Exception ex) {
            // #60: let it propagate as a 500 (via GlobalExceptionHandler) so Stripe
            // redelivers instead of permanently losing the payment status. Because it
            // escapes the @Transactional method, the dedupe row is rolled back too, so
            // the redelivery re-runs from scratch.
            log.error("Error processing Stripe webhook {} — will 500 for redelivery", safeEventId(payload), ex);
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "Webhook processing failed");
        }
    }

    private static String safeEventId(String payload) {
        try {
            return new ObjectMapper().readTree(payload).path("id").asText("");
        } catch (Exception e) {
            return "?";
        }
    }
}
