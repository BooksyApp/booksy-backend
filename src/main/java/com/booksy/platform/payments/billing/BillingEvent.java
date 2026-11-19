package com.booksy.platform.payments.billing;

import java.time.Instant;
import java.util.Map;

/** A provider webhook, normalised so domain code never sees a provider's payload shape. */
public record BillingEvent(String id, Kind kind, String rawType, SubscriptionData subscription,
                           InvoiceData invoice, CheckoutData checkout) {

    public enum Kind {
        SUBSCRIPTION_UPSERT, SUBSCRIPTION_DELETED, TRIAL_ENDING,
        INVOICE_UPSERT, INVOICE_PAID, INVOICE_PAYMENT_FAILED, INVOICE_ACTION_REQUIRED,
        CHECKOUT_COMPLETED, CHECKOUT_EXPIRED, OTHER
    }

    /** status: TRIALING, ACTIVE, PAST_DUE, INCOMPLETE or CANCELLED. */
    public record SubscriptionData(String subscriptionId, String customerId, String priceId, String status,
                                   Instant currentPeriodEnd, Instant trialEnd, boolean cancelAtPeriodEnd,
                                   Map<String, String> metadata) {}

    /** status: DRAFT, OPEN, PAID, VOID or UNCOLLECTIBLE. Amounts are in major units. */
    public record InvoiceData(String invoiceId, String customerId, String subscriptionId, String number,
                              String status, java.math.BigDecimal amountDue, java.math.BigDecimal amountPaid,
                              String currency, Instant periodStart, Instant periodEnd, String hostedUrl,
                              String pdfUrl, int attemptCount, Instant createdAt, Instant paidAt) {}

    public record CheckoutData(String sessionId, String mode, String paymentRef, String customerId,
                               Map<String, String> metadata) {}
}
