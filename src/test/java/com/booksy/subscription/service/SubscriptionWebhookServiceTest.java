package com.booksy.subscription.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.util.HexFormat;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import com.booksy.platform.payments.StripeGate;
import com.booksy.platform.web.RedirectUrlValidator;
import com.booksy.subscription.config.StripeBillingProperties;
import com.booksy.subscription.controller.SubscriptionController;

/** The billing webhook verifies against the admin-stored secret first, the server config second. */
class SubscriptionWebhookServiceTest {

    private static final String PAYLOAD = "{\"id\":\"evt_1\",\"type\":\"customer.subscription.updated\"}";

    private StripeGate gate;
    private StripeBillingProperties props;
    private SubscriptionWebhookService svc;

    @BeforeEach
    void setUp() {
        gate = mock(StripeGate.class);
        props = new StripeBillingProperties();
        props.setEnabled(true);
        svc = new SubscriptionWebhookService(mock(JdbcTemplate.class), mock(SubscriptionService.class), props, gate);
    }

    private static String sign(String secret) throws Exception {
        long ts = System.currentTimeMillis() / 1000;
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        String sig = HexFormat.of().formatHex(mac.doFinal((ts + "." + PAYLOAD).getBytes(StandardCharsets.UTF_8)));
        return "t=" + ts + ",v1=" + sig;
    }

    @Test
    void wrongSecretIsRejected() throws Exception {
        when(gate.billingWebhookSecret()).thenReturn("whsec_stored");
        assertThat(svc.verifyWebhookEvent(PAYLOAD, sign("whsec_other"))).isFalse();
    }

    @Test
    void adminStoredSecretIsUsed() throws Exception {
        when(gate.billingWebhookSecret()).thenReturn("whsec_stored");
        props.setWebhookSecret("whsec_config");
        assertThat(svc.verifyWebhookEvent(PAYLOAD, sign("whsec_stored"))).isTrue();
        // the config value is only a fallback: it must not also be accepted while a stored one exists
        assertThat(svc.verifyWebhookEvent(PAYLOAD, sign("whsec_config"))).isFalse();
    }

    @Test
    void serverConfigIsTheFallbackWhenNothingIsStored() throws Exception {
        when(gate.billingWebhookSecret()).thenReturn("");
        props.setWebhookSecret("whsec_config");
        assertThat(svc.verifyWebhookEvent(PAYLOAD, sign("whsec_config"))).isTrue();
    }

    @Test
    void noSecretAnywhereRejects() throws Exception {
        when(gate.billingWebhookSecret()).thenReturn("");
        assertThat(svc.verifyWebhookEvent(PAYLOAD, sign("whsec_anything"))).isFalse();
        assertThat(svc.verifyWebhookEvent(PAYLOAD, null)).isFalse();
    }

    @Test
    void endpointAnswers400ForAWrongSecretAnd200ForTheStoredOne() throws Exception {
        when(gate.billingWebhookSecret()).thenReturn("whsec_stored");
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new SubscriptionController(
                mock(SubscriptionService.class), svc, props,
                new RedirectUrlValidator("https://getbooqi.tech", "https://getbooqi.tech/activity"))).build();

        mvc.perform(MockMvcRequestBuilders.post("/api/subscriptions/webhook")
                        .contentType(MediaType.APPLICATION_JSON).content(PAYLOAD)
                        .header("Stripe-Signature", sign("whsec_wrong")))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isBadRequest());
        mvc.perform(MockMvcRequestBuilders.post("/api/subscriptions/webhook")
                        .contentType(MediaType.APPLICATION_JSON).content(PAYLOAD)
                        .header("Stripe-Signature", sign("whsec_stored")))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk());
    }
}
