package com.booksy.payment.wallet;

import java.util.Map;

import com.stripe.exception.StripeException;
import com.stripe.model.checkout.Session;
import com.stripe.param.checkout.SessionCreateParams;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.platform.payments.StripeGate;

/**
 * Top-up through Stripe Checkout. Test keys only unless the platform explicitly allows live ones
 * ({@code wallet.allow_live_stripe}): the wallet is not cleared for real money yet.
 */
@Component
public class StripeTopupProvider implements WalletTopupProvider {

    public static final String PAYMENT_TYPE = "booqi_wallet_topup";

    private final StripeGate stripe;
    private final org.springframework.jdbc.core.JdbcTemplate jdbc;

    public StripeTopupProvider(StripeGate stripe, org.springframework.jdbc.core.JdbcTemplate jdbc) {
        this.stripe = stripe;
        this.jdbc = jdbc;
    }

    @Override
    public String name() {
        return "STRIPE";
    }

    @Override
    public Verified verify(String providerRef) {
        stripe.requireStripe();
        stripe.settings();
        try {
            Session s = Session.retrieve(providerRef);
            return new Verified(s.getMetadata() == null ? null : s.getMetadata().get("topupRef"),
                    java.math.BigDecimal.valueOf(s.getAmountTotal() == null ? 0 : s.getAmountTotal(), 2),
                    "paid".equals(s.getPaymentStatus()));
        } catch (StripeException e) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Payment provider error");
        }
    }

    @Override
    public Started start(Request r) {
        stripe.requireStripe();
        String secret = stripe.settings().secretKey();
        boolean live = secret != null && secret.startsWith("sk_live");
        if (live && !"true".equalsIgnoreCase(jdbc.queryForList(
                "SELECT value FROM platform_settings WHERE key = 'wallet.allow_live_stripe'", String.class)
                .stream().findFirst().orElse("false"))) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Wallet top-up is test-mode only");
        }
        try {
            Map<String, String> meta = Map.of("paymentType", PAYMENT_TYPE, "topupRef", r.topupRef());
            SessionCreateParams params = SessionCreateParams.builder()
                    .setMode(SessionCreateParams.Mode.PAYMENT)
                    .setCustomerEmail(r.customerEmail())
                    .setSuccessUrl(r.successUrl() + (r.successUrl().contains("?") ? "&" : "?") + "session_id={CHECKOUT_SESSION_ID}")
                    .setCancelUrl(r.cancelUrl())
                    .putAllMetadata(meta)
                    .setPaymentIntentData(SessionCreateParams.PaymentIntentData.builder()
                            .setDescription("booqi balance top-up").putAllMetadata(meta).build())
                    .addLineItem(SessionCreateParams.LineItem.builder()
                            .setQuantity(1L)
                            .setPriceData(SessionCreateParams.LineItem.PriceData.builder()
                                    .setCurrency(r.currency().toLowerCase())
                                    .setUnitAmount(r.amount().movePointRight(2).longValueExact())
                                    .setProductData(SessionCreateParams.LineItem.PriceData.ProductData.builder()
                                            .setName("booqi balance").build())
                                    .build())
                            .build())
                    .build();
            Session s = Session.create(params);
            return new Started(s.getId(), s.getUrl());
        } catch (StripeException e) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Payment provider error");
        }
    }
}
