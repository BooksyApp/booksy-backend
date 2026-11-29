package com.booksy.booking.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Map;

import com.stripe.exception.StripeException;
import com.stripe.model.Refund;
import com.stripe.model.checkout.Session;
import com.stripe.net.Webhook;
import com.stripe.param.RefundCreateParams;
import com.stripe.param.checkout.SessionCreateParams;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.platform.payments.StripeGate;

@Service
@Slf4j
public class PaymentService {

    private final StripeGate stripe;
    private final JdbcTemplate jdbc;   // #109: only to label a charge with something readable

    /** Deploy switch for the first release: pay at the salon only (same key the public config reads). */
    @org.springframework.beans.factory.annotation.Value("${app.online-payments.enabled:false}")
    private boolean onlinePaymentsSwitch;

    public static final String ONLINE_PAYMENT_DISABLED = "ONLINE_PAYMENT_DISABLED";

    public PaymentService(StripeGate stripe, JdbcTemplate jdbc) {
        this.stripe = stripe;
        this.jdbc = jdbc;
    }

    /**
     * #302: whether a real payment provider is configured. The booking flow uses this to
     * decide whether a required deposit can actually be collected up front — with Stripe
     * disabled the deposit is still computed and recorded (#244), but the booking is not
     * flipped to PENDING_DEPOSIT and nothing is auto-cancelled for non-payment.
     *
     * <p>#107: asked of the gate rather than of this object's own configuration, because
     * the key can now be set from the back office and this answer has to change with it
     * rather than at the next restart. The gate also owns pushing the key into the Stripe
     * SDK's static field, which is why nothing here initialises it any more.
     */
    public boolean isStripeEnabled() {
        return stripe.isStripeEnabled();
    }

    // package-private for PaymentServiceTest (rounding is the fiddly bit worth pinning)
    static long toCents(BigDecimal amount) {
        return amount.movePointRight(2).setScale(0, RoundingMode.HALF_UP).longValueExact();
    }

    /** True when Stripe is configured and switched on (the web only offers "Pay online" then). */
    public boolean isOnlineEnabled() {
        return stripe.isStripeEnabled();
    }

    /** True only when the deploy switch is on AND Stripe works: the same answer /api/public/platform gives as onlinePayments. */
    public boolean isOnlinePaymentsLive() {
        return onlinePaymentsSwitch && stripe.isStripeEnabled();
    }

    /** Customer purchases (gift card, wallet top-up, shop) call this first: 403 + ONLINE_PAYMENT_DISABLED while payment is off. */
    public void requireOnlinePaymentsLive() {
        if (!isOnlinePaymentsLive()) {
            throw new com.booksy.platform.web.CodedStatusException(HttpStatus.FORBIDDEN,
                    "Onlayn ödəniş hələ aktiv deyil", ONLINE_PAYMENT_DISABLED);
        }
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
        return createCheckoutSession(bookingId, businessId, amount, currency, successUrl, cancelUrl,
                customerEmail, paymentType, null);
    }

    /**
     * One session for a whole multi-service visit: {@code bookingIds} (all of the visit's
     * appointments) ride in the metadata so the webhook marks every one of them paid, and
     * {@code amount} is their combined price. No {@code payment_method_types} is set on
     * purpose — Checkout then offers whatever is enabled for the account in the Stripe
     * dashboard AND valid for the currency (card, BLIK and Przelewy24 for PLN).
     */
    public String createCheckoutSession(long bookingId, Long businessId, BigDecimal amount, String currency,
            String successUrl, String cancelUrl, String customerEmail, String paymentType,
            java.util.List<Long> bookingIds) {
        return createCheckoutSession(bookingId, businessId, amount, currency, successUrl, cancelUrl,
                customerEmail, paymentType, bookingIds, null);
    }

    /** {@code extraMetadata} rides on the session (FG-W6-04: the payment link it settles). */
    public String createCheckoutSession(long bookingId, Long businessId, BigDecimal amount, String currency,
            String successUrl, String cancelUrl, String customerEmail, String paymentType,
            java.util.List<Long> bookingIds, Map<String, String> extraMetadata) {
        if (!stripe.isStripeEnabled()) {
            log.info("Stripe disabled - returning mock session for booking {}", bookingId);
            return "mock-session-" + bookingId;
        }
        try {
            Map<String, Object> ctx = BookingChargeLabel.context(jdbc, bookingId);
            String kind = "deposit".equals(paymentType) ? "Deposit" : "Payment";
            String label = BookingChargeLabel.describe(bookingId, ctx, kind);
            Map<String, String> meta = BookingChargeLabel.metadata(bookingId, ctx, kind);

            SessionCreateParams.Builder builder = SessionCreateParams.builder()
                .setMode(SessionCreateParams.Mode.PAYMENT)
                .setCustomerEmail(customerEmail)
                .setSuccessUrl(successUrl + (successUrl.contains("?") ? "&" : "?")
                    + "session_id={CHECKOUT_SESSION_ID}")
                .setCancelUrl(cancelUrl)
                .putAllMetadata(meta)
                .putMetadata("bookingId", String.valueOf(bookingId))
                // #109: a session's metadata does NOT reach the PaymentIntent it creates.
                // The dashboard shows payments, not sessions, so without this the charge a
                // dispute is actually about is the one piece with nothing attached to it.
                .setPaymentIntentData(SessionCreateParams.PaymentIntentData.builder()
                        .setDescription(label)
                        .putAllMetadata(meta)
                        .build());
            if (businessId != null) {
                builder.putMetadata("businessId", String.valueOf(businessId));   // #163
            }
            if (paymentType != null && !paymentType.isBlank()) {
                builder.putMetadata("paymentType", paymentType);   // #302
            }
            if (extraMetadata != null) {
                builder.putAllMetadata(extraMetadata);
            }
            if (bookingIds != null && bookingIds.size() > 1) {
                builder.putMetadata("bookingIds",
                        bookingIds.stream().map(String::valueOf).collect(java.util.stream.Collectors.joining(",")));
            }
            SessionCreateParams params = builder
                .addLineItem(SessionCreateParams.LineItem.builder()
                    .setQuantity(1L)
                    .setPriceData(SessionCreateParams.LineItem.PriceData.builder()
                        .setCurrency(currency != null ? currency : "usd")
                        .setUnitAmount(toCents(amount))
                        .setProductData(SessionCreateParams.LineItem.PriceData.ProductData.builder()
                            // #109: "Booking #8412" told the customer nothing on the payment
                            // page and told nobody anything in the Stripe dashboard. Same
                            // label the off-session charge uses, so a card that was declined
                            // and then paid here produces two lines that read alike.
                            .setName(label)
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
     * A Checkout Session for something that is not a booking (a gift card, a wallet top-up, a shop
     * order). {@code metadata} carries what the verified webhook needs to find the order again; the
     * amount is always the server's. With Stripe off this returns a mock url and nothing is charged.
     */
    public String createPurchaseSession(String label, BigDecimal amount, String currency, String successUrl,
            String cancelUrl, String customerEmail, Map<String, String> metadata) {
        return createPurchaseSession(label, amount, currency, successUrl, cancelUrl, customerEmail, metadata, 0);
    }

    /** {@code expiresInMinutes} above 0 closes the session after that long (Stripe allows 30 minutes to 24 hours). */
    public String createPurchaseSession(String label, BigDecimal amount, String currency, String successUrl,
            String cancelUrl, String customerEmail, Map<String, String> metadata, int expiresInMinutes) {
        if (!stripe.isStripeEnabled()) {
            return "mock-session-" + metadata.getOrDefault("paymentType", "purchase");
        }
        try {
            SessionCreateParams.Builder builder = SessionCreateParams.builder()
                .setMode(SessionCreateParams.Mode.PAYMENT)
                .setCustomerEmail(customerEmail)
                .setSuccessUrl(successUrl + (successUrl.contains("?") ? "&" : "?") + "session_id={CHECKOUT_SESSION_ID}")
                .setCancelUrl(cancelUrl)
                .putAllMetadata(metadata)
                .setPaymentIntentData(SessionCreateParams.PaymentIntentData.builder()
                        .setDescription(label).putAllMetadata(metadata).build())
                .addLineItem(SessionCreateParams.LineItem.builder()
                    .setQuantity(1L)
                    .setPriceData(SessionCreateParams.LineItem.PriceData.builder()
                        .setCurrency(currency == null ? "usd" : currency.toLowerCase())
                        .setUnitAmount(toCents(amount))
                        .setProductData(SessionCreateParams.LineItem.PriceData.ProductData.builder()
                            .setName(label).build())
                        .build())
                    .build());
            if (expiresInMinutes > 0) {
                builder.setExpiresAt(java.time.Instant.now().plusSeconds(Math.max(30, expiresInMinutes) * 60L).getEpochSecond());
            }
            Session session = Session.create(builder.build());
            log.info("Created Stripe purchase session {} ({})", session.getId(), metadata.get("paymentType"));
            return session.getUrl();
        } catch (StripeException ex) {
            log.error("Failed to create Stripe purchase session: {}", ex.getMessage());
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
        return refund(paymentIntentId, amount, reason, null);
    }

    /** As above, with a Stripe idempotency key so a retried request cannot refund twice. */
    public String refund(String paymentIntentId, BigDecimal amount, String reason, String idempotencyKey) {
        String refundId = issueRefund(paymentIntentId, amount, reason, idempotencyKey);
        // Every provider refund (booking, sale, deposit, cancellation fee) passes here, so this is the one
        // place the salon's payable is offset. A no-op unless the intent was an online payment booqi owes on.
        if (settlementApi != null) settlementApi.recordOnlineRefund(paymentIntentId, amount, refundId);
        return refundId;
    }

    private com.booksy.payment.api.SettlementApi settlementApi;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setSettlementApi(com.booksy.payment.api.SettlementApi settlementApi) {
        this.settlementApi = settlementApi;
    }

    private String issueRefund(String paymentIntentId, BigDecimal amount, String reason, String idempotencyKey) {
        if (!stripe.isStripeEnabled() || paymentIntentId == null || paymentIntentId.isBlank()) {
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
            Refund refund = idempotencyKey == null ? Refund.create(b.build())
                    : Refund.create(b.build(), com.stripe.net.RequestOptions.builder()
                            .setIdempotencyKey(idempotencyKey).build());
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
        if (!stripe.isStripeEnabled()) {
            log.warn("Rejecting webhook: Stripe is disabled");
            return false;
        }
        // #107: the back office can set this too, so it is read through the gate rather
        // than straight off the environment — a secret typed into the panel has to be the
        // one a signature is checked against.
        String webhookSecret = stripe.webhookSecret();
        if (webhookSecret == null || webhookSecret.isBlank()) {
            log.warn("Rejecting webhook: no Stripe webhook secret is configured");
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
