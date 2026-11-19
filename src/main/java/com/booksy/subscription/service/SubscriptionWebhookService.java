package com.booksy.subscription.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.stripe.exception.SignatureVerificationException;
import com.stripe.net.Webhook;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.booksy.subscription.config.StripeBillingProperties;

/**
 * #295: the DB side of the Stripe Billing webhook, mirroring
 * {@code com.booksy.booking.service.PaymentWebhookService}'s pattern — raw JSON tree
 * parsing (not the full Stripe SDK {@code Event} model) plus the shared
 * {@code stripe_events} dedupe table (Stripe delivers at-least-once).
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class SubscriptionWebhookService {

    private final JdbcTemplate jdbc;
    private final SubscriptionService subscriptionService;
    private final StripeBillingProperties properties;
    private final com.booksy.platform.payments.StripeGate stripeGate;

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /**
     * #295: verifies the signature against the BILLING webhook secret (a distinct
     * Stripe webhook endpoint/secret from the payment one in PaymentService) — the
     * billing webhook is public (no JWT), so this is the only thing standing between
     * an attacker and marking a business's subscription ACTIVE for free. Fails closed.
     */
    public boolean verifyWebhookEvent(String payload, String sigHeader) {
        if (!properties.isEnabled()) {
            log.warn("Rejecting billing webhook: Stripe Billing is disabled");
            return false;
        }
        // The secret saved in the admin panel wins; the server config is the fallback.
        String webhookSecret = stripeGate.billingWebhookSecret();
        if (webhookSecret == null || webhookSecret.isBlank()) webhookSecret = properties.getWebhookSecret();
        if (webhookSecret == null || webhookSecret.isBlank()) {
            log.warn("Rejecting billing webhook: no billing webhook secret (admin setting or stripe.billing.webhook-secret)");
            return false;
        }
        try {
            Webhook.constructEvent(payload, sigHeader, webhookSecret);
            return true;
        } catch (SignatureVerificationException | RuntimeException ex) {
            log.warn("Invalid Stripe Billing webhook signature: {}", ex.getMessage());
            return false;
        }
    }

    @Transactional
    public String process(String payload) {
        JsonNode root;
        try {
            root = MAPPER.readTree(payload);
        } catch (Exception ex) {
            log.error("Malformed Stripe Billing webhook payload: {}", ex.getMessage());
            return "malformed";
        }
        String eventId = root.path("id").asText("");
        String eventType = root.path("type").asText("");

        if (!eventId.isBlank()) {
            int inserted = jdbc.update(
                    "INSERT INTO stripe_events (event_id, event_type) VALUES (?, ?) ON CONFLICT (event_id) DO NOTHING",
                    eventId, eventType);
            if (inserted == 0) {
                log.info("Duplicate Stripe Billing event {} ({}) — already processed", eventId, eventType);
                return "duplicate";
            }
        }

        JsonNode object = root.path("data").path("object");
        switch (eventType) {
            case "customer.subscription.created", "customer.subscription.updated" -> {
                JsonNode metadata = object.path("metadata");
                Long businessId = metadata.hasNonNull("businessId")
                        ? Long.parseLong(metadata.path("businessId").asText()) : null;
                String planKey = metadata.path("planKey").asText(null);
                subscriptionService.upsertFromStripe(
                        businessId,
                        planKey,
                        object.path("customer").asText(null),
                        object.path("id").asText(null),
                        object.path("status").asText(null),
                        object.hasNonNull("current_period_end") ? object.path("current_period_end").asLong() : null);
            }
            case "customer.subscription.deleted" ->
                    subscriptionService.markCancelled(object.path("id").asText(null));
            case "invoice.payment_failed" -> {
                String subscriptionId = object.path("subscription").asText(null);
                if (subscriptionId != null) {
                    subscriptionService.markPastDue(subscriptionId);
                }
            }
            default -> log.info("Ignoring unhandled Stripe Billing event type: {}", eventType);
        }
        return "received";
    }
}
