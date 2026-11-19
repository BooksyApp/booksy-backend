package com.booksy.subscription.service;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.result.MockMvcResultMatchers;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import com.booksy.platform.payments.billing.BillingEvent;
import com.booksy.platform.payments.billing.BillingProviderException;
import com.booksy.subscription.controller.SubscriptionController;

/** The webhook endpoint answers 400 when the provider rejects the signature and 200 otherwise. */
class SubscriptionWebhookServiceTest {

    @Test
    void endpointAnswers400ForABadSignatureAnd200ForAGoodOne() throws Exception {
        SubscriptionWebhookService svc = mock(SubscriptionWebhookService.class);
        BillingEvent ev = new BillingEvent("evt_1", BillingEvent.Kind.OTHER, "x", null, null, null);
        when(svc.verify(any(), org.mockito.ArgumentMatchers.eq("bad")))
                .thenThrow(BillingProviderException.badSignature("no"));
        when(svc.verify(any(), org.mockito.ArgumentMatchers.eq("good"))).thenReturn(ev);
        when(svc.process(ev)).thenReturn("received");
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new SubscriptionController(
                mock(SubscriptionService.class), svc, null, null, null, null, null, null, null, null)).build();

        mvc.perform(MockMvcRequestBuilders.post("/api/subscriptions/webhook")
                .contentType(MediaType.APPLICATION_JSON).content("{}").header("Stripe-Signature", "bad"))
                .andExpect(MockMvcResultMatchers.status().isBadRequest());
        mvc.perform(MockMvcRequestBuilders.post("/api/subscriptions/webhook")
                .contentType(MediaType.APPLICATION_JSON).content("{}").header("Stripe-Signature", "good"))
                .andExpect(MockMvcResultMatchers.status().isOk());
    }
}
