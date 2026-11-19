package com.booksy.platform.payments.billing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.util.HexFormat;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import com.booksy.platform.payments.StripeGate;

/** Webhook signature (admin-stored secret first, config fallback) and Stripe-payload normalisation. */
class StripeBillingProviderTest {

    private static final String PAYLOAD = "{\"id\":\"evt_1\",\"type\":\"customer.subscription.updated\",\"data\":{\"object\":"
            + "{\"id\":\"sub_1\",\"customer\":\"cus_1\",\"status\":\"past_due\",\"cancel_at_period_end\":true,"
            + "\"metadata\":{\"businessId\":\"7\"},\"items\":{\"data\":[{\"price\":{\"id\":\"price_1\"},\"current_period_end\":1900000000}]}}}}";

    private StripeGate gate;
    private TestProviderFx fx;
    private StripeBillingProvider provider;

    @BeforeEach
    void setUp() {
        gate = mock(StripeGate.class);
        fx = mock(TestProviderFx.class);
        when(gate.isStripeEnabled()).thenReturn(true);
        provider = new StripeBillingProvider(gate, fx);
        ReflectionTestUtils.setField(provider, "billingFlag", true);
        ReflectionTestUtils.setField(provider, "envWebhookSecret", "");
    }

    private static String sign(String payload, String secret) throws Exception {
        long ts = System.currentTimeMillis() / 1000;
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        String sig = HexFormat.of().formatHex(mac.doFinal((ts + "." + payload).getBytes(StandardCharsets.UTF_8)));
        return "t=" + ts + ",v1=" + sig;
    }

    @Test
    void wrongSecretIsRejected() throws Exception {
        when(gate.billingWebhookSecret()).thenReturn("whsec_stored");
        assertThatThrownBy(() -> provider.verifyAndParse(PAYLOAD, sign(PAYLOAD, "whsec_other")))
                .isInstanceOfSatisfying(BillingProviderException.class, e -> assertThat(e.isSignatureProblem()).isTrue());
    }

    @Test
    void adminStoredSecretWinsOverConfig() throws Exception {
        when(gate.billingWebhookSecret()).thenReturn("whsec_stored");
        ReflectionTestUtils.setField(provider, "envWebhookSecret", "whsec_config");
        assertThat(provider.verifyAndParse(PAYLOAD, sign(PAYLOAD, "whsec_stored")).kind())
                .isEqualTo(BillingEvent.Kind.SUBSCRIPTION_UPSERT);
        assertThatThrownBy(() -> provider.verifyAndParse(PAYLOAD, sign(PAYLOAD, "whsec_config")))
                .isInstanceOf(BillingProviderException.class);
    }

    @Test
    void configIsTheFallbackAndNoSecretFailsClosed() throws Exception {
        when(gate.billingWebhookSecret()).thenReturn("");
        assertThatThrownBy(() -> provider.verifyAndParse(PAYLOAD, sign(PAYLOAD, "whsec_anything")))
                .isInstanceOf(BillingProviderException.class);
        ReflectionTestUtils.setField(provider, "envWebhookSecret", "whsec_config");
        assertThat(provider.verifyAndParse(PAYLOAD, sign(PAYLOAD, "whsec_config"))).isNotNull();
        assertThatThrownBy(() -> provider.verifyAndParse(PAYLOAD, null)).isInstanceOf(BillingProviderException.class);
    }

    @Test
    void aDisabledProviderRefusesEverything() throws Exception {
        when(gate.isStripeEnabled()).thenReturn(false);
        when(gate.billingWebhookSecret()).thenReturn("whsec_stored");
        assertThatThrownBy(() -> provider.verifyAndParse(PAYLOAD, sign(PAYLOAD, "whsec_stored")))
                .isInstanceOf(BillingProviderException.class);
    }

    @Test
    void aSubscriptionIsNormalised() {
        BillingEvent e = StripeBillingProvider.parse(PAYLOAD);
        BillingEvent.SubscriptionData s = e.subscription();
        assertThat(s.subscriptionId()).isEqualTo("sub_1");
        assertThat(s.status()).isEqualTo("PAST_DUE");
        assertThat(s.priceId()).isEqualTo("price_1");
        assertThat(s.cancelAtPeriodEnd()).isTrue();
        assertThat(s.currentPeriodEnd().getEpochSecond()).isEqualTo(1900000000L);   // read from the item (newer API)
        assertThat(s.metadata()).containsEntry("businessId", "7");
    }

    @Test
    void anInvoiceReadsItsSubscriptionFromEitherApiShape() {
        String older = "{\"id\":\"e\",\"type\":\"invoice.payment_failed\",\"data\":{\"object\":{\"id\":\"in_1\",\"customer\":\"c\","
                + "\"subscription\":\"sub_old\",\"status\":\"open\",\"amount_due\":2900,\"currency\":\"eur\",\"attempt_count\":2}}}";
        String newer = "{\"id\":\"e\",\"type\":\"invoice.paid\",\"data\":{\"object\":{\"id\":\"in_2\",\"customer\":\"c\","
                + "\"parent\":{\"subscription_details\":{\"subscription\":\"sub_new\"}},\"status\":\"paid\",\"amount_paid\":2900,\"currency\":\"eur\"}}}";

        BillingEvent a = StripeBillingProvider.parse(older);
        BillingEvent b = StripeBillingProvider.parse(newer);

        assertThat(a.kind()).isEqualTo(BillingEvent.Kind.INVOICE_PAYMENT_FAILED);
        assertThat(a.invoice().subscriptionId()).isEqualTo("sub_old");
        assertThat(a.invoice().amountDue()).isEqualByComparingTo("29.00");
        assertThat(a.invoice().attemptCount()).isEqualTo(2);
        assertThat(b.kind()).isEqualTo(BillingEvent.Kind.INVOICE_PAID);
        assertThat(b.invoice().subscriptionId()).isEqualTo("sub_new");
        assertThat(b.invoice().status()).isEqualTo("PAID");
    }

    @Test
    void checkoutEventsAndUnknownTypes() {
        String done = "{\"id\":\"e\",\"type\":\"checkout.session.completed\",\"data\":{\"object\":{\"id\":\"cs_1\",\"mode\":\"payment\","
                + "\"payment_intent\":\"pi_1\",\"metadata\":{\"paymentType\":\"message_pack\",\"purchaseId\":\"5\"}}}}";
        BillingEvent e = StripeBillingProvider.parse(done);
        assertThat(e.kind()).isEqualTo(BillingEvent.Kind.CHECKOUT_COMPLETED);
        assertThat(e.checkout().metadata()).containsEntry("paymentType", "message_pack");
        assertThat(e.checkout().paymentRef()).isEqualTo("pi_1");
        assertThat(StripeBillingProvider.parse("{\"id\":\"e\",\"type\":\"charge.refunded\",\"data\":{\"object\":{}}}").kind())
                .isEqualTo(BillingEvent.Kind.OTHER);
    }

    @Test
    void amountsConvertToMinorUnitsWithoutDrift() {
        assertThat(StripeBillingProvider.minor(new java.math.BigDecimal("29.00"))).isEqualTo(2900L);
        assertThat(StripeBillingProvider.minor(new java.math.BigDecimal("0.10"))).isEqualTo(10L);
        assertThat(StripeBillingProvider.minor(new java.math.BigDecimal("19.995"))).isEqualTo(2000L);
    }

    @Test
    void aznIsConvertedToEurAtTheAdminRateAndFlaggedAsATestConversion() {
        when(fx.aznToEur()).thenReturn(new java.math.BigDecimal("0.5200"));

        BillingProvider.ChargeAmount c = provider.chargeAmount(new java.math.BigDecimal("30.00"), "AZN");

        assertThat(c.currency()).isEqualTo("EUR");
        assertThat(c.amount()).isEqualByComparingTo("15.60");
        assertThat(c.converted()).isTrue();
        assertThat(c.rate()).isEqualByComparingTo("0.52");
    }

    @Test
    void aStripeCurrencyIsNotTouched() {
        BillingProvider.ChargeAmount c = provider.chargeAmount(new java.math.BigDecimal("29.00"), "eur");

        assertThat(c.amount()).isEqualByComparingTo("29.00");
        assertThat(c.currency()).isEqualTo("EUR");
        assertThat(c.converted()).isFalse();
    }

    @Test
    void aznWithoutARateRefusesInsteadOfGuessing() {
        when(fx.aznToEur()).thenReturn(null);

        assertThatThrownBy(() -> provider.chargeAmount(new java.math.BigDecimal("30"), "AZN"))
                .isInstanceOf(BillingProviderException.class).hasMessageContaining("rate");
    }
}
