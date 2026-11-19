package com.booksy.subscription.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.booksy.growth.api.PromotionApi;
import com.booksy.platform.payments.billing.BillingEvent;
import com.booksy.platform.payments.billing.BillingProvider;
import com.booksy.platform.payments.billing.BillingProviderException;

/**
 * The billing webhook endpoint: verified and normalised by {@link BillingProvider}, deduplicated
 * on the shared {@code stripe_events} table (providers deliver at-least-once), then applied.
 * Every handler is idempotent, so a redelivery after a partial failure is safe.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class SubscriptionWebhookService {

    private final JdbcTemplate jdbc;
    private final BillingProvider provider;
    private final SubscriptionService subscriptions;
    private final BillingInvoiceService invoices;
    private final MessagePackService messagePacks;
    private final CustomChargeService customCharges;
    private final PromotionApi promotions;
    private final ReferralCreditService referralCredits;
    private final com.booksy.subscription.repository.BusinessSubscriptionRepository subscriptionRepo;

    /** Verifies and parses; throws {@link BillingProviderException} (signature problem) when it must be refused. */
    public BillingEvent verify(String payload, String sigHeader) {
        return provider.verifyAndParse(payload, sigHeader);
    }

    @Transactional
    public String process(BillingEvent event) {
        if (event.id() != null && !event.id().isBlank()) {
            int inserted = jdbc.update(
                    "INSERT INTO stripe_events (event_id, event_type) VALUES (?, ?) ON CONFLICT (event_id) DO NOTHING",
                    event.id(), event.rawType());
            if (inserted == 0) {
                log.info("Duplicate billing event {} ({}) — already processed", event.id(), event.rawType());
                return "duplicate";
            }
        }
        switch (event.kind()) {
            case SUBSCRIPTION_UPSERT -> subscriptions.applySubscription(event.subscription());
            case SUBSCRIPTION_DELETED -> subscriptions.applyDeleted(event.subscription());
            case TRIAL_ENDING -> log.info("Trial ending for subscription {}", event.subscription().subscriptionId());
            case INVOICE_UPSERT -> invoices.upsert(event.invoice());
            case INVOICE_PAID -> {
                invoices.upsert(event.invoice());
                subscriptions.onInvoicePaid(event.invoice().subscriptionId());
                BillingEvent.InvoiceData inv = event.invoice();
                // First real payment of a subscription: the referrer of this salon earns its free month.
                if (inv.subscriptionId() != null && inv.amountPaid() != null && inv.amountPaid().signum() > 0) {
                    subscriptionRepo.findByStripeSubscriptionId(inv.subscriptionId())
                            .ifPresent(sub -> referralCredits.onSubscriptionPaid(sub.getBusinessId()));
                }
            }
            case INVOICE_PAYMENT_FAILED -> {
                invoices.upsert(event.invoice());
                subscriptions.onInvoiceFailed(event.invoice().subscriptionId());
            }
            case INVOICE_ACTION_REQUIRED -> {
                invoices.upsert(event.invoice());
                subscriptions.onActionRequired(event.invoice().subscriptionId());
            }
            case CHECKOUT_COMPLETED -> checkoutCompleted(event.checkout());
            case CHECKOUT_EXPIRED -> {
                String type = event.checkout().metadata().get("paymentType");
                messagePacks.onCheckoutExpired(type, event.checkout().metadata(), event.checkout().sessionId());
            }
            default -> log.info("Ignoring unhandled billing event type: {}", event.rawType());
        }
        return "received";
    }

    /**
     * A one-off Checkout reaching this endpoint (a salon may register one endpoint for everything).
     * Subscriptions complete through their own subscription events, so only packs and promotions here.
     */
    private void checkoutCompleted(BillingEvent.CheckoutData c) {
        String type = c.metadata().get("paymentType");
        if (messagePacks.onCheckoutCompleted(type, c.metadata(), c.sessionId(), c.paymentRef())) return;
        if (customCharges.onCheckoutCompleted(type, c.metadata(), c.sessionId(), c.paymentRef())) return;
        if ("promotion".equals(type) && c.metadata().get("promotionId") != null) {
            try {
                promotions.activatePaidPromotion(Long.parseLong(c.metadata().get("promotionId")), c.paymentRef());
            } catch (NumberFormatException e) {
                log.warn("Promotion checkout {} carried a bad promotionId", c.sessionId());
            }
        }
    }
}
