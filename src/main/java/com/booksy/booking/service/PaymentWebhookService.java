package com.booksy.booking.service;

import java.math.BigDecimal;
import java.util.Map;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * #72: the DB side of the Stripe payment flow that used to sit inline in
 * {@code PaymentController} — the checkout-session lookup + currency resolution, and
 * the webhook's {@code stripe_events} dedupe and {@code payment_status} update. The
 * pure Stripe-SDK calls stay in {@link PaymentService}; webhook-signature verification
 * and redirect-URL sanitisation stay in the controller.
 */
@Service
@Slf4j
public class PaymentWebhookService {

    private final JdbcTemplate jdbc;
    private final PaymentService paymentService;

    // #174: one shared, thread-safe mapper instead of `new ObjectMapper()` per webhook call.
    private static final ObjectMapper MAPPER = new ObjectMapper();

    public PaymentWebhookService(JdbcTemplate jdbc, PaymentService paymentService) {
        this.jdbc = jdbc;
        this.paymentService = paymentService;
    }

    /**
     * Build a Stripe Checkout Session for a booking. {@code successUrl}/{@code cancelUrl}
     * are already sanitised by the controller (#39). Returns the legacy
     * {@code {"checkoutUrl": ...}} shape, or the {@code #136} no-payment-required flag.
     */
    public Map<String, String> createCheckout(long bookingId, String safeSuccessUrl, String safeCancelUrl) {
        // Fetch booking price and client email from DB
        Map<String, Object> booking;
        try {
            booking = jdbc.queryForMap(
                "SELECT price, client_email, business_id, payment_status FROM appointments WHERE id = ?", bookingId);
        } catch (Exception ex) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Booking not found: " + bookingId);
        }
        // #262: don't open a second checkout for a booking that's already been paid.
        if ("PAID".equals(booking.get("payment_status"))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This booking is already paid");
        }
        BigDecimal price = (BigDecimal) booking.get("price");
        String email = (String) booking.get("client_email");
        // #215: use the business's own currency, not a hardcoded "usd".
        String currency = "usd";
        Object bizId = booking.get("business_id");
        Long businessId = bizId instanceof Number n ? n.longValue() : null;
        if (bizId != null) {
            try {
                String c = jdbc.queryForObject(
                    "SELECT currency FROM businesses WHERE id = ?", String.class, bizId);
                if (c != null && !c.isBlank()) currency = c.toLowerCase();   // Stripe wants lowercase ISO
            } catch (Exception ignored) { /* unknown business — fall back to usd */ }
        }
        if (price == null || price.compareTo(BigDecimal.ZERO) <= 0) {
            return Map.of("checkoutUrl", "no-payment-required", "paymentRequired", "false");  // #136: keep the legacy key, add a flag
        }
        // #163: carry the owning business into the session metadata so the webhook can
        // scope its payment_status update to that tenant.
        String url = paymentService.createCheckoutSession(
                bookingId, businessId, price, currency, safeSuccessUrl, safeCancelUrl, email);
        return Map.of("checkoutUrl", url);
    }

    /**
     * Process a Stripe webhook whose signature the controller has already verified.
     * Returns {@code "duplicate"} or {@code "received"}; throws a 500 (#60) on a
     * processing failure so Stripe redelivers — the {@code @Transactional} rollback
     * also discards the {@code #61} dedupe row so the redelivery re-runs from scratch.
     */
    @Transactional
    public String process(String payload) {
        try {
            // `payload` is the exact byte string Stripe signed and verifyWebhookEvent()
            // just validated — parsing it here is reading verified data, not trusting an
            // unauthenticated caller. (#174: reuse a shared mapper, not a fresh one.)
            JsonNode root = MAPPER.readTree(payload);
            String eventId = root.path("id").asText("");
            String eventType = root.path("type").asText("");

            // #61: Stripe delivers at-least-once — record the event id first and skip if
            // we have already handled it. ON CONFLICT DO NOTHING → 0 rows means duplicate.
            if (!eventId.isBlank()) {
                int inserted = jdbc.update(
                        "INSERT INTO stripe_events (event_id, event_type) VALUES (?, ?) ON CONFLICT (event_id) DO NOTHING",
                        eventId, eventType);
                if (inserted == 0) {
                    log.info("Duplicate Stripe event {} ({}) — already processed", eventId, eventType);
                    return "duplicate";
                }
            }

            if ("checkout.session.completed".equals(eventType)) {
                JsonNode object = root.path("data").path("object");
                JsonNode metadata = object.path("metadata");
                String bookingIdStr = metadata.path("bookingId").asText(null);
                if (bookingIdStr == null) {
                    bookingIdStr = object.path("client_reference_id").asText(null);
                }
                String businessIdStr = metadata.path("businessId").asText(null);
                // #238: keep the PaymentIntent so a later refund can target it.
                String paymentIntent = object.path("payment_intent").asText(null);
                if (bookingIdStr != null && !bookingIdStr.isEmpty()) {
                    long bookingId = Long.parseLong(bookingIdStr);
                    // #163: scope the update to the business named in the session metadata
                    // (which we set when creating the session). A valid Stripe event can
                    // still only be trusted as far as its own metadata; matching both keys
                    // keeps a session that names booking X from flipping a different
                    // tenant's row if the ids were ever reused. Sessions created before
                    // #163 have no businessId — fall back to id-only for those.
                    int rows;
                    if (businessIdStr != null && !businessIdStr.isEmpty()) {
                        rows = jdbc.update(
                            "UPDATE appointments SET payment_status = 'PAID', "
                            + "stripe_payment_intent = COALESCE(?, stripe_payment_intent), updated_at = NOW() "
                            + "WHERE id = ? AND business_id = ?",
                            paymentIntent, bookingId, Long.parseLong(businessIdStr));
                    } else {
                        rows = jdbc.update(
                            "UPDATE appointments SET payment_status = 'PAID', "
                            + "stripe_payment_intent = COALESCE(?, stripe_payment_intent), updated_at = NOW() "
                            + "WHERE id = ?",
                            paymentIntent, bookingId);
                    }
                    if (rows == 0) {
                        // Unknown booking (or business mismatch) — nothing we can do; don't
                        // make Stripe retry forever.
                        log.warn("Stripe webhook {} references unknown booking {} (business {})",
                                eventId, bookingId, businessIdStr);
                    } else {
                        log.info("Marked booking {} as PAID via Stripe webhook {}", bookingId, eventId);
                    }
                }
            }
            // "received" only after the DB work has committed.
            return "received";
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
            return MAPPER.readTree(payload).path("id").asText("");
        } catch (Exception e) {
            return "?";
        }
    }
}
