package com.booksy.platform.payments.billing;

import java.math.BigDecimal;
import java.util.Map;

/**
 * What booqi needs from a payment provider to bill a SALON (plans, one-off purchases, invoice
 * items, balance credits, refunds, webhooks). Stripe is the only implementation today; Epoint (AZ)
 * is expected next, so domain code must depend on this interface and never on a provider SDK.
 *
 * <p>Amounts are {@link BigDecimal} in major units (12.50 EUR); an implementation converts to
 * whatever its API wants. Every write that must not run twice takes an idempotency key, which an
 * implementation maps to the provider's own mechanism or emulates.
 *
 * <p>Implementations throw {@link BillingProviderException} (never a provider-specific exception).
 */
public interface BillingProvider {

    /** Stable id stored next to provider references, for example {@code "stripe"}. */
    String id();

    /** Configured and switched on. When false, callers must degrade honestly, not pretend to charge. */
    boolean enabled();

    // ----- customers -----

    /** Creates the provider-side customer for a salon. */
    String createCustomer(CustomerSpec spec, String idempotencyKey);

    record CustomerSpec(String email, String name, Map<String, String> metadata) {}

    // ----- amounts -----

    /**
     * What the provider will actually be asked to charge for {@code amount} {@code currency}. The
     * default is the amount as is. A provider that cannot bill a currency (Stripe has no AZN)
     * converts here, and says so, so the admin can show both figures. Domain records never change.
     *
     * @throws BillingProviderException when a needed conversion rate is not configured
     */
    default ChargeAmount chargeAmount(BigDecimal amount, String currency) {
        return new ChargeAmount(amount, currency, false, null);
    }

    /** {@code converted} true means this is a test-provider-only conversion from the record's currency. */
    record ChargeAmount(BigDecimal amount, String currency, boolean converted, BigDecimal rate) {}

    // ----- checkout -----

    CheckoutLink createSubscriptionCheckout(SubscriptionCheckout request);

    CheckoutLink createOneOffCheckout(OneOffCheckout request);

    record CheckoutLink(String sessionId, String url) {}

    /** A monthly amount passed inline at checkout / update time; the provider keeps no price list. */
    record RecurringPrice(String name, BigDecimal amount, String currency) {}

    /**
     * @param trialDays 0 for none; with a trial no card is required up front
     * @param metadata  copied onto the subscription itself so its events can be tied to a salon
     */
    record SubscriptionCheckout(String customerId, RecurringPrice price, int trialDays,
                                String successUrl, String cancelUrl, Map<String, String> metadata) {}

    /** One line, charged now. {@code metadata} comes back on the checkout-completed event. */
    record OneOffCheckout(String customerId, String customerEmail, String description, BigDecimal amount,
                          String currency, String successUrl, String cancelUrl, Map<String, String> metadata) {}

    // ----- subscriptions -----

    /**
     * Puts a new inline monthly amount on the subscription. {@code prorate} true charges/credits the
     * difference now ("apply now"); false leaves this period as billed and uses the new amount from
     * the next invoice ("from next period"). {@code metadata} is merged onto the subscription.
     */
    SubscriptionInfo changeSubscriptionPrice(String subscriptionId, RecurringPrice price, boolean prorate,
                                             Map<String, String> metadata);

    /** @param atPeriodEnd true keeps the plan until the paid period ends. */
    SubscriptionInfo cancelSubscription(String subscriptionId, boolean atPeriodEnd);

    /** Undoes a cancel-at-period-end. */
    SubscriptionInfo resumeSubscription(String subscriptionId);

    record SubscriptionInfo(String subscriptionId, String status, boolean cancelAtPeriodEnd) {}

    // ----- invoices -----

    /** Adds a line to the customer's next invoice and returns its provider id. */
    String createInvoiceItem(String customerId, BigDecimal amount, String currency, String description,
                             Map<String, String> metadata, String idempotencyKey);

    /**
     * Invoices the customer's pending items now, as a standalone invoice payable by link (no card
     * on file is assumed). Returns the provider invoice id.
     */
    String createStandaloneInvoice(String customerId, String currency, int daysUntilDue,
                                   Map<String, String> metadata, String idempotencyKey);

    /** Credits the customer's balance; it is taken off the next invoice automatically. */
    String creditCustomerBalance(String customerId, BigDecimal amount, String currency, String description,
                                 String idempotencyKey);

    /** @param amount null refunds everything. */
    String refund(String paymentRef, BigDecimal amount, String idempotencyKey);

    // ----- webhooks -----

    /**
     * Verifies the signature of a billing webhook and turns the provider's payload into a
     * normalised event. Throws {@link BillingProviderException} when the signature is wrong or
     * no secret is configured (fail closed).
     */
    BillingEvent verifyAndParse(String payload, String signatureHeader);
}
