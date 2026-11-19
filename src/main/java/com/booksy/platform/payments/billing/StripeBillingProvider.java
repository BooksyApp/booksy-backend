package com.booksy.platform.payments.billing;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.stripe.exception.SignatureVerificationException;
import com.stripe.exception.StripeException;
import com.stripe.model.Customer;
import com.stripe.model.Invoice;
import com.stripe.model.InvoiceItem;
import com.stripe.model.Refund;
import com.stripe.model.Subscription;
import com.stripe.model.checkout.Session;
import com.stripe.net.RequestOptions;
import com.stripe.net.Webhook;
import com.stripe.param.CustomerBalanceTransactionCreateParams;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.booksy.platform.payments.StripeGate;

/**
 * The only class that talks to the Stripe SDK for salon billing. Test mode today; swapping the
 * provider means another {@link BillingProvider} bean, not touching the domain code.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class StripeBillingProvider implements BillingProvider {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final StripeGate gate;
    private final TestProviderFx fx;

    /** Billing's own on/off (default on); the Stripe keys themselves come from {@link StripeGate}. */
    @Value("${stripe.billing.enabled:true}")
    private boolean billingFlag;

    /** Server-config fallback for the billing endpoint's signing secret (the admin panel wins). */
    @Value("${stripe.billing.webhook-secret:}")
    private String envWebhookSecret;

    @Override
    public String id() {
        return "stripe";
    }

    @Override
    public boolean enabled() {
        return billingFlag && gate.isStripeEnabled();
    }

    private void require() {
        if (!enabled()) throw new BillingProviderException("Payments are not configured");
    }

    private static RequestOptions opts(String idempotencyKey) {
        RequestOptions.RequestOptionsBuilder b = RequestOptions.builder();
        if (idempotencyKey != null && !idempotencyKey.isBlank()) b.setIdempotencyKey(idempotencyKey);
        return b.build();
    }

    static long minor(BigDecimal amount) {
        return amount.movePointRight(2).setScale(0, RoundingMode.HALF_UP).longValueExact();
    }

    private static BillingProviderException wrap(StripeException e) {
        return new BillingProviderException("Payment provider error: " + e.getMessage(), e);
    }

    @Override
    public String createCustomer(CustomerSpec spec, String idempotencyKey) {
        require();
        try {
            Map<String, Object> p = new HashMap<>();
            if (spec.email() != null) p.put("email", spec.email());
            if (spec.name() != null) p.put("name", spec.name());
            if (spec.metadata() != null) p.put("metadata", spec.metadata());
            return Customer.create(p, opts(idempotencyKey)).getId();
        } catch (StripeException e) {
            throw wrap(e);
        }
    }

    // ----- amounts (test-provider-only conversion) -----

    /** Currencies the Stripe account cannot bill; converted to EUR at the admin-set rate. */
    private static final java.util.Set<String> UNSUPPORTED = java.util.Set.of("AZN");

    @Override
    public ChargeAmount chargeAmount(BigDecimal amount, String currency) {
        String cur = currency == null ? "" : currency.toUpperCase();
        if (!UNSUPPORTED.contains(cur)) return new ChargeAmount(amount, cur, false, null);
        BigDecimal rate = fx.aznToEur();
        if (rate == null) throw new BillingProviderException("AZN to EUR rate is not set (admin Settings)");
        return new ChargeAmount(amount.multiply(rate).setScale(2, RoundingMode.HALF_UP), "EUR", true, rate);
    }

    @Override
    public CheckoutLink createSubscriptionCheckout(SubscriptionCheckout r) {
        require();
        try {
            Map<String, Object> p = new HashMap<>();
            p.put("mode", "subscription");
            p.put("customer", r.customerId());
            p.put("success_url", r.successUrl());
            p.put("cancel_url", r.cancelUrl());
            p.put("line_items", java.util.List.of(Map.of("price_data", recurring(r.price(), null), "quantity", 1)));
            Map<String, Object> sub = new HashMap<>();
            if (r.metadata() != null) sub.put("metadata", r.metadata());
            if (r.trialDays() > 0) {
                sub.put("trial_period_days", r.trialDays());
                // A trial needs no card until it ends.
                p.put("payment_method_collection", "if_required");
            }
            p.put("subscription_data", sub);
            if (r.metadata() != null) p.put("metadata", r.metadata());
            Session s = Session.create(p);
            return new CheckoutLink(s.getId(), s.getUrl());
        } catch (StripeException e) {
            throw wrap(e);
        }
    }

    @Override
    public CheckoutLink createOneOffCheckout(OneOffCheckout r) {
        require();
        try {
            Map<String, Object> p = new HashMap<>();
            p.put("mode", "payment");
            if (r.customerId() != null) p.put("customer", r.customerId());
            else if (r.customerEmail() != null) p.put("customer_email", r.customerEmail());
            p.put("success_url", r.successUrl());
            p.put("cancel_url", r.cancelUrl());
            Map<String, Object> product = Map.of("name", r.description());
            Map<String, Object> priceData = new LinkedHashMap<>();
            ChargeAmount c = chargeAmount(r.amount(), r.currency());
            priceData.put("currency", c.currency().toLowerCase());
            priceData.put("unit_amount", minor(c.amount()));
            priceData.put("product_data", product);
            p.put("line_items", java.util.List.of(Map.of("price_data", priceData, "quantity", 1)));
            if (r.metadata() != null) p.put("metadata", r.metadata());
            Session s = Session.create(p);
            return new CheckoutLink(s.getId(), s.getUrl());
        } catch (StripeException e) {
            throw wrap(e);
        }
    }

    /** Inline recurring price_data; {@code productId} is only needed when updating an existing item. */
    private Map<String, Object> recurring(RecurringPrice price, String productId) {
        ChargeAmount c = chargeAmount(price.amount(), price.currency());
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("currency", c.currency().toLowerCase());
        d.put("unit_amount", minor(c.amount()));
        d.put("recurring", Map.of("interval", "month"));
        if (productId != null) d.put("product", productId);
        else d.put("product_data", Map.of("name", price.name()));
        return d;
    }

    @Override
    public SubscriptionInfo changeSubscriptionPrice(String subscriptionId, RecurringPrice price, boolean prorate,
                                                    Map<String, String> metadata) {
        require();
        try {
            Subscription current = Subscription.retrieve(subscriptionId);
            com.stripe.model.SubscriptionItem item = current.getItems().getData().get(0);
            // price_data on an update needs a product id: reuse the one Checkout created for this
            // subscription, so nothing is created or maintained in the Stripe catalogue by hand.
            String productId = item.getPrice().getProduct();
            Map<String, Object> p = new HashMap<>();
            p.put("items", java.util.List.of(Map.of("id", item.getId(), "price_data", recurring(price, productId))));
            p.put("proration_behavior", prorate ? "create_prorations" : "none");
            p.put("cancel_at_period_end", false);
            if (metadata != null && !metadata.isEmpty()) p.put("metadata", metadata);
            Subscription s = current.update(p);
            return new SubscriptionInfo(s.getId(), s.getStatus(), Boolean.TRUE.equals(s.getCancelAtPeriodEnd()));
        } catch (StripeException e) {
            throw wrap(e);
        }
    }

    @Override
    public SubscriptionInfo cancelSubscription(String subscriptionId, boolean atPeriodEnd) {
        require();
        try {
            Subscription current = Subscription.retrieve(subscriptionId);
            Subscription s = atPeriodEnd ? current.update(Map.of("cancel_at_period_end", true)) : current.cancel();
            return new SubscriptionInfo(s.getId(), s.getStatus(), Boolean.TRUE.equals(s.getCancelAtPeriodEnd()));
        } catch (StripeException e) {
            throw wrap(e);
        }
    }

    @Override
    public SubscriptionInfo resumeSubscription(String subscriptionId) {
        require();
        try {
            Subscription s = Subscription.retrieve(subscriptionId).update(Map.of("cancel_at_period_end", false));
            return new SubscriptionInfo(s.getId(), s.getStatus(), Boolean.TRUE.equals(s.getCancelAtPeriodEnd()));
        } catch (StripeException e) {
            throw wrap(e);
        }
    }

    @Override
    public String createInvoiceItem(String customerId, BigDecimal amount, String currency, String description,
                                    Map<String, String> metadata, String idempotencyKey) {
        require();
        try {
            Map<String, Object> p = new HashMap<>();
            p.put("customer", customerId);
            ChargeAmount c = chargeAmount(amount, currency);
            p.put("amount", minor(c.amount()));
            p.put("currency", c.currency().toLowerCase());
            p.put("description", description);
            if (metadata != null) p.put("metadata", metadata);
            return InvoiceItem.create(p, opts(idempotencyKey)).getId();
        } catch (StripeException e) {
            throw wrap(e);
        }
    }

    @Override
    public String createStandaloneInvoice(String customerId, String currency, int daysUntilDue,
                                          Map<String, String> metadata, String idempotencyKey) {
        require();
        try {
            Map<String, Object> p = new HashMap<>();
            p.put("customer", customerId);
            p.put("currency", chargeAmount(BigDecimal.ONE, currency).currency().toLowerCase());
            p.put("collection_method", "send_invoice");
            p.put("days_until_due", daysUntilDue);
            p.put("pending_invoice_items_behavior", "include");
            if (metadata != null) p.put("metadata", metadata);
            Invoice inv = Invoice.create(p, opts(idempotencyKey));
            Invoice finalized = inv.finalizeInvoice();
            try {
                finalized.sendInvoice();
            } catch (StripeException e) {
                // Finalised is what matters: the hosted link exists and the salon sees it in the hub.
                log.warn("Invoice {} finalised but not emailed: {}", finalized.getId(), e.getMessage());
            }
            return finalized.getId();
        } catch (StripeException e) {
            throw wrap(e);
        }
    }

    @Override
    public String creditCustomerBalance(String customerId, BigDecimal amount, String currency, String description,
                                        String idempotencyKey) {
        require();
        try {
            // Negative amount = credit to the customer.
            ChargeAmount c = chargeAmount(amount, currency);
            CustomerBalanceTransactionCreateParams params = CustomerBalanceTransactionCreateParams.builder()
                    .setAmount(-minor(c.amount()))
                    .setCurrency(c.currency().toLowerCase())
                    .setDescription(description)
                    .build();
            return new com.stripe.StripeClient(gate.settings().secretKey()).customers().balanceTransactions()
                    .create(customerId, params, opts(idempotencyKey)).getId();
        } catch (StripeException e) {
            throw wrap(e);
        }
    }

    @Override
    public String refund(String paymentRef, BigDecimal amount, String idempotencyKey) {
        require();
        try {
            Map<String, Object> p = new HashMap<>();
            p.put("payment_intent", paymentRef);
            if (amount != null) p.put("amount", minor(amount));
            return Refund.create(p, opts(idempotencyKey)).getId();
        } catch (StripeException e) {
            throw wrap(e);
        }
    }

    // ----- webhooks -----

    @Override
    public BillingEvent verifyAndParse(String payload, String signatureHeader) {
        if (!enabled()) throw BillingProviderException.badSignature("Billing is disabled");
        String secret = gate.billingWebhookSecret();
        if (secret == null || secret.isBlank()) secret = envWebhookSecret;
        if (secret == null || secret.isBlank()) {
            throw BillingProviderException.badSignature("No billing webhook secret configured");
        }
        try {
            Webhook.constructEvent(payload, signatureHeader, secret);
        } catch (SignatureVerificationException | RuntimeException e) {
            throw BillingProviderException.badSignature("Invalid billing webhook signature");
        }
        return parse(payload);
    }

    /** Package-private for tests: payload to normalised event, no signature involved. */
    static BillingEvent parse(String payload) {
        JsonNode root;
        try {
            root = MAPPER.readTree(payload);
        } catch (Exception e) {
            throw new BillingProviderException("Malformed webhook payload");
        }
        String id = root.path("id").asText("");
        String type = root.path("type").asText("");
        JsonNode o = root.path("data").path("object");
        switch (type) {
            case "customer.subscription.created", "customer.subscription.updated",
                 "customer.subscription.paused", "customer.subscription.resumed" -> {
                return new BillingEvent(id, BillingEvent.Kind.SUBSCRIPTION_UPSERT, type, subscription(o), null, null);
            }
            case "customer.subscription.deleted" -> {
                return new BillingEvent(id, BillingEvent.Kind.SUBSCRIPTION_DELETED, type, subscription(o), null, null);
            }
            case "customer.subscription.trial_will_end" -> {
                return new BillingEvent(id, BillingEvent.Kind.TRIAL_ENDING, type, subscription(o), null, null);
            }
            case "invoice.created", "invoice.finalized", "invoice.updated", "invoice.voided",
                 "invoice.marked_uncollectible" -> {
                return new BillingEvent(id, BillingEvent.Kind.INVOICE_UPSERT, type, null, invoice(o), null);
            }
            case "invoice.paid", "invoice.payment_succeeded" -> {
                return new BillingEvent(id, BillingEvent.Kind.INVOICE_PAID, type, null, invoice(o), null);
            }
            case "invoice.payment_failed" -> {
                return new BillingEvent(id, BillingEvent.Kind.INVOICE_PAYMENT_FAILED, type, null, invoice(o), null);
            }
            case "invoice.payment_action_required" -> {
                return new BillingEvent(id, BillingEvent.Kind.INVOICE_ACTION_REQUIRED, type, null, invoice(o), null);
            }
            case "checkout.session.completed", "checkout.session.async_payment_succeeded" -> {
                return new BillingEvent(id, BillingEvent.Kind.CHECKOUT_COMPLETED, type, null, null, checkout(o));
            }
            case "checkout.session.expired", "checkout.session.async_payment_failed" -> {
                return new BillingEvent(id, BillingEvent.Kind.CHECKOUT_EXPIRED, type, null, null, checkout(o));
            }
            default -> {
                return new BillingEvent(id, BillingEvent.Kind.OTHER, type, null, null, null);
            }
        }
    }

    private static BillingEvent.SubscriptionData subscription(JsonNode o) {
        JsonNode item = o.path("items").path("data").path(0);
        // Newer API versions moved the period to the item; older ones keep it on the subscription.
        long end = o.hasNonNull("current_period_end") ? o.path("current_period_end").asLong()
                : item.path("current_period_end").asLong(0);
        return new BillingEvent.SubscriptionData(
                text(o, "id"), text(o, "customer"), item.path("price").path("id").asText(null),
                mapStatus(o.path("status").asText(null)),
                end > 0 ? Instant.ofEpochSecond(end) : null,
                o.hasNonNull("trial_end") ? Instant.ofEpochSecond(o.path("trial_end").asLong()) : null,
                o.path("cancel_at_period_end").asBoolean(false) || o.hasNonNull("cancel_at"),
                metadata(o.path("metadata")));
    }

    private static BillingEvent.InvoiceData invoice(JsonNode o) {
        String sub = text(o, "subscription");
        if (sub == null) sub = o.path("parent").path("subscription_details").path("subscription").asText(null);
        JsonNode paid = o.path("status_transitions").path("paid_at");
        return new BillingEvent.InvoiceData(
                text(o, "id"), text(o, "customer"), sub, text(o, "number"),
                mapInvoiceStatus(o.path("status").asText(null)),
                major(o.path("amount_due").asLong(0)), major(o.path("amount_paid").asLong(0)),
                o.path("currency").asText("").toUpperCase(),
                o.hasNonNull("period_start") ? Instant.ofEpochSecond(o.path("period_start").asLong()) : null,
                o.hasNonNull("period_end") ? Instant.ofEpochSecond(o.path("period_end").asLong()) : null,
                text(o, "hosted_invoice_url"), text(o, "invoice_pdf"), o.path("attempt_count").asInt(0),
                o.hasNonNull("created") ? Instant.ofEpochSecond(o.path("created").asLong()) : null,
                paid.isNumber() && paid.asLong() > 0 ? Instant.ofEpochSecond(paid.asLong()) : null);
    }

    private static BillingEvent.CheckoutData checkout(JsonNode o) {
        return new BillingEvent.CheckoutData(text(o, "id"), text(o, "mode"), text(o, "payment_intent"),
                text(o, "customer"), metadata(o.path("metadata")));
    }

    private static String text(JsonNode o, String field) {
        JsonNode n = o.path(field);
        return n.isTextual() ? n.asText() : null;
    }

    private static Map<String, String> metadata(JsonNode n) {
        Map<String, String> m = new HashMap<>();
        n.fields().forEachRemaining(e -> m.put(e.getKey(), e.getValue().asText()));
        return m;
    }

    private static BigDecimal major(long minor) {
        return BigDecimal.valueOf(minor, 2);
    }

    static String mapStatus(String s) {
        if (s == null) return "ACTIVE";
        return switch (s) {
            case "trialing" -> "TRIALING";
            case "past_due", "unpaid", "paused" -> "PAST_DUE";
            case "incomplete" -> "INCOMPLETE";
            case "canceled", "incomplete_expired" -> "CANCELLED";
            default -> "ACTIVE";
        };
    }

    private static String mapInvoiceStatus(String s) {
        if (s == null) return "OPEN";
        return switch (s) {
            case "draft" -> "DRAFT";
            case "paid" -> "PAID";
            case "void" -> "VOID";
            case "uncollectible" -> "UNCOLLECTIBLE";
            default -> "OPEN";
        };
    }
}
