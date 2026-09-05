package com.booksy.booking.service;

import java.math.BigDecimal;
import java.math.RoundingMode;

import jakarta.annotation.PostConstruct;

import com.stripe.Stripe;
import com.stripe.exception.StripeException;
import com.stripe.model.Refund;
import com.stripe.model.checkout.Session;
import com.stripe.net.Webhook;
import com.stripe.param.RefundCreateParams;
import com.stripe.param.checkout.SessionCreateParams;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
@Slf4j
public class PaymentService {

    @Value("${stripe.secret-key:}")
    private String stripeSecretKey;

    @Value("${stripe.enabled:false}")
    private boolean stripeEnabled;

    /**
     * #302: whether a real payment provider is configured. The booking flow uses this to
     * decide whether a required deposit can actually be collected up front — with Stripe
     * disabled the deposit is still computed and recorded (#244), but the booking is not
     * flipped to PENDING_DEPOSIT and nothing is auto-cancelled for non-payment.
     */
    public boolean isStripeEnabled() {
        return stripeEnabled && !stripeSecretKey.isBlank();
    }

    @PostConstruct
    public void init() {
        if (isStripeEnabled()) {
            Stripe.apiKey = stripeSecretKey;
            log.info("Stripe initialized");
        } else {
            log.info("Stripe disabled (stripe.enabled=false or no key configured)");
        }
    }

    // package-private for PaymentServiceTest (rounding is the fiddly bit worth pinning)
    static long toCents(BigDecimal amount) {
        return amount.movePointRight(2).setScale(0, RoundingMode.HALF_UP).longValueExact();
    }

    public String createCheckoutSession(long bookingId, Long businessId, BigDecimal amount, String currency,
            String successUrl, String cancelUrl, String customerEmail) {
        return createCheckoutSession(bookingId, businessId, amount, currency, successUrl, cancelUrl, customerEmail, null);
    }

    /**
     * #302: {@code paymentType} distinguishes a deposit checkout (charging only part
     * of the appointment price) from the default full-payment one — the webhook reads
     * it back from the session metadata to decide whether to mark the appointment
     * fully PAID or just flip deposit_paid.
     */
    public String createCheckoutSession(long bookingId, Long businessId, BigDecimal amount, String currency,
            String successUrl, String cancelUrl, String customerEmail, String paymentType) {
        if (!stripeEnabled || stripeSecretKey.isBlank()) {
            log.info("Stripe disabled - returning mock session for booking {}", bookingId);
            return "mock-session-" + bookingId;
        }
        try {
            SessionCreateParams.Builder builder = SessionCreateParams.builder()
                .setMode(SessionCreateParams.Mode.PAYMENT)
                .setCustomerEmail(customerEmail)
                .setSuccessUrl(successUrl + "?session_id={CHECKOUT_SESSION_ID}")
                .setCancelUrl(cancelUrl)
                .putMetadata("bookingId", String.valueOf(bookingId));
            if (businessId != null) {
                builder.putMetadata("businessId", String.valueOf(businessId));   // #163
            }
            if (paymentType != null && !paymentType.isBlank()) {
                builder.putMetadata("paymentType", paymentType);   // #302
            }
            SessionCreateParams params = builder
                .addLineItem(SessionCreateParams.LineItem.builder()
                    .setQuantity(1L)
                    .setPriceData(SessionCreateParams.LineItem.PriceData.builder()
                        .setCurrency(currency != null ? currency : "usd")
                        .setUnitAmount(toCents(amount))
                        .setProductData(SessionCreateParams.LineItem.PriceData.ProductData.builder()
                            .setName("Booking #" + bookingId)
                            .build())
                        .build())
                    .build())
                .build();
            Session session = Session.create(params);
            log.info("Created Stripe checkout session {} for booking {}", session.getId(), bookingId);
            return session.getUrl();
        } catch (StripeException ex) {
            log.error("Failed to create Stripe session for booking {}: {}", bookingId, ex.getMessage());
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Payment provider error: " + ex.getMessage());
        }
    }

    /**
     * #238: issue a Stripe refund against a PaymentIntent. When Stripe is disabled (or
     * there is no intent to target) this is a no-op that returns a synthetic id so the
     * caller can still record the refund and flip {@code payment_status}. A Stripe
     * failure is a 502 — the caller must not mark the booking REFUNDED if the money
     * didn't actually move.
     *
     * @param amount null → full refund of the intent; otherwise a partial amount.
     */
    public String refund(String paymentIntentId, BigDecimal amount, String reason) {
        if (!stripeEnabled || stripeSecretKey.isBlank() || paymentIntentId == null || paymentIntentId.isBlank()) {
            log.info("Stripe disabled / no intent — recording refund without a provider call (reason: {})", reason);
            return "mock-refund-" + System.currentTimeMillis();
        }
        try {
            RefundCreateParams.Builder b = RefundCreateParams.builder().setPaymentIntent(paymentIntentId);
            if (amount != null) {
                b.setAmount(toCents(amount));
            }
            if (reason != null && !reason.isBlank()) {
                b.putMetadata("reason", reason);
            }
            Refund refund = Refund.create(b.build());
            log.info("Issued Stripe refund {} for intent {}", refund.getId(), paymentIntentId);
            return refund.getId();
        } catch (StripeException ex) {
            log.error("Stripe refund failed for intent {}: {}", paymentIntentId, ex.getMessage());
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Refund provider error: " + ex.getMessage());
        }
    }

    /**
     * Verify a Stripe webhook. FAILS CLOSED: the webhook endpoint is public (Stripe
     * calls it with no JWT), so the signature is the only thing standing between an
     * attacker and marking arbitrary bookings PAID. If Stripe is disabled or the
     * webhook secret is unset, no legitimate Stripe call can be verified, so we
     * reject rather than trust an unauthenticated caller.
     */
    public boolean verifyWebhookEvent(String payload, String sigHeader) {
        if (!stripeEnabled || stripeSecretKey.isBlank()) {
            log.warn("Rejecting webhook: Stripe is disabled");
            return false;
        }
        String webhookSecret = System.getenv("STRIPE_WEBHOOK_SECRET");
        if (webhookSecret == null || webhookSecret.isBlank()) {
            log.warn("Rejecting webhook: STRIPE_WEBHOOK_SECRET is not set");
            return false;
        }
        try {
            Webhook.constructEvent(payload, sigHeader, webhookSecret);
            return true;
        } catch (Exception ex) {
            log.warn("Invalid Stripe webhook signature: {}", ex.getMessage());
            return false;
        }
    }
}
