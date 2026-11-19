package com.booksy.booking.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.booking.service.PaymentService;
import com.booksy.platform.web.RedirectUrlValidator;

/** #60 (5xx on failure) + #61 (event-id dedupe) for the Stripe webhook. */
class PaymentWebhookTest {

    private PaymentService payments;
    private JdbcTemplate jdbc;
    private PaymentController controller;

    private static final String EVENT = """
            {"id":"evt_1","type":"checkout.session.completed",
             "data":{"object":{"metadata":{"bookingId":"55"}}}}""";

    /** #163: a session that also carries the owning business in its metadata. */
    private static final String EVENT_WITH_BUSINESS = """
            {"id":"evt_2","type":"checkout.session.completed",
             "data":{"object":{"metadata":{"bookingId":"55","businessId":"9"}}}}""";

    /** #238: a session that carries the PaymentIntent id. */
    private static final String EVENT_WITH_INTENT = """
            {"id":"evt_3","type":"checkout.session.completed",
             "data":{"object":{"payment_intent":"pi_123","metadata":{"bookingId":"55"}}}}""";

    /** #302: a deposit checkout only charges part of the price — it must never mark the booking PAID. */
    private static final String EVENT_WITH_DEPOSIT = """
            {"id":"evt_4","type":"checkout.session.completed",
             "data":{"object":{"metadata":{"bookingId":"55","businessId":"9","paymentType":"deposit"}}}}""";

    @BeforeEach
    void setUp() {
        payments = mock(PaymentService.class);
        jdbc = mock(JdbcTemplate.class);
        controller = new PaymentController(payments,
                new com.booksy.booking.service.PaymentWebhookService(jdbc, payments,
                        mock(com.booksy.payment.api.CommissionApi.class),
                        mock(com.booksy.booking.service.PaymentRecoveryService.class),
                        mock(com.booksy.payment.api.StripeConnectApi.class),
                        mock(com.booksy.growth.api.PromotionApi.class),
                        mock(com.booksy.booking.service.OnlinePurchaseWebhook.class),
                        mock(com.booksy.subscription.api.BillingPurchaseApi.class)),
                mock(com.booksy.booking.service.RefundService.class),
                mock(RedirectUrlValidator.class), mock(com.booksy.booking.api.BookingRefs.class));
        when(payments.verifyWebhookEvent(any(), any())).thenReturn(true);
    }

    @Test
    @DisplayName("a fresh event marks the booking PAID and returns 200")
    void freshEventProcessed() {
        when(jdbc.update(contains("INSERT INTO stripe_events"), eq("evt_1"), anyString())).thenReturn(1);
        when(jdbc.update(contains("UPDATE appointments SET payment_status"), isNull(), eq(55L))).thenReturn(1);

        ResponseEntity<String> res = controller.handleWebhook(EVENT, "sig");

        assertThat(res.getStatusCode().value()).isEqualTo(200);
        verify(jdbc).update(contains("UPDATE appointments SET payment_status"), isNull(), eq(55L));
    }

    @Test
    @DisplayName("#163: businessId in metadata scopes the update to that tenant")
    void businessScopedUpdate() {
        when(jdbc.update(contains("INSERT INTO stripe_events"), eq("evt_2"), anyString())).thenReturn(1);
        when(jdbc.update(contains("business_id = ?"), isNull(), eq(55L), eq(9L))).thenReturn(1);

        ResponseEntity<String> res = controller.handleWebhook(EVENT_WITH_BUSINESS, "sig");

        assertThat(res.getStatusCode().value()).isEqualTo(200);
        verify(jdbc).update(contains("business_id = ?"), isNull(), eq(55L), eq(9L));
    }

    @Test
    @DisplayName("#238: the PaymentIntent id from the session is persisted")
    void paymentIntentCaptured() {
        when(jdbc.update(contains("INSERT INTO stripe_events"), eq("evt_3"), anyString())).thenReturn(1);
        when(jdbc.update(contains("stripe_payment_intent"), eq("pi_123"), eq(55L))).thenReturn(1);

        ResponseEntity<String> res = controller.handleWebhook(EVENT_WITH_INTENT, "sig");

        assertThat(res.getStatusCode().value()).isEqualTo(200);
        verify(jdbc).update(contains("stripe_payment_intent"), eq("pi_123"), eq(55L));
    }

    @Test
    @DisplayName("FG-W6-04: a paid payment-link session settles the booking and closes the link, once")
    void paymentLinkSessionClosesTheLink() {
        String event = """
                {"id":"evt_pl","type":"checkout.session.completed",
                 "data":{"object":{"payment_intent":"pi_9","metadata":{"bookingId":"55","businessId":"9",
                 "paymentType":"paylink","paymentLinkId":"7f9c5a52-0d7c-4b0e-8f3a-2f6f0c1a9b11"}}}}""";
        when(jdbc.update(contains("INSERT INTO stripe_events"), eq("evt_pl"), anyString())).thenReturn(1, 0);
        when(jdbc.update(contains("payment_status = 'PAID'"), any(), eq(55L), eq(9L))).thenReturn(1);

        assertThat(controller.handleWebhook(event, "sig").getBody()).isEqualTo("received");
        verify(jdbc).update(contains("UPDATE payment_links SET status = 'PAID'"),
                eq("7f9c5a52-0d7c-4b0e-8f3a-2f6f0c1a9b11"));
        // Stripe redelivers the same event: recorded as a duplicate, the link is not touched again.
        assertThat(controller.handleWebhook(event, "sig").getBody()).isEqualTo("duplicate");
        verify(jdbc, org.mockito.Mockito.times(1)).update(contains("UPDATE payment_links SET status = 'PAID'"), any(Object[].class));
    }

    @Test
    @DisplayName("#302: a deposit session marks deposit_paid — never the full booking PAID, never a sale")
    void depositSessionMarksDepositPaidNotFullPayment() {
        when(jdbc.update(contains("INSERT INTO stripe_events"), eq("evt_4"), anyString())).thenReturn(1);
        when(jdbc.update(contains("deposit_paid"), eq(55L), eq(9L))).thenReturn(1);

        ResponseEntity<String> res = controller.handleWebhook(EVENT_WITH_DEPOSIT, "sig");

        assertThat(res.getStatusCode().value()).isEqualTo(200);
        // deposit branch → deposit_paid=true + payment_status=PENDING (full payment still pending)
        verify(jdbc).update(contains("deposit_paid"), eq(55L), eq(9L));
        // ...and NOT the full-payment side-effects: no stripe_payment_intent write, no sale row.
        verify(jdbc, never()).update(contains("stripe_payment_intent"), any(Object[].class));
        verify(jdbc, never()).update(contains("INSERT INTO sales"), any(Object[].class));
    }

    @Test
    @DisplayName("a duplicate event is skipped (no appointment update) and returns 200")
    void duplicateSkipped() {
        when(jdbc.update(contains("INSERT INTO stripe_events"), eq("evt_1"), anyString())).thenReturn(0); // conflict

        ResponseEntity<String> res = controller.handleWebhook(EVENT, "sig");

        assertThat(res.getStatusCode().value()).isEqualTo(200);
        assertThat(res.getBody()).isEqualTo("duplicate");
        verify(jdbc, never()).update(contains("UPDATE appointments SET payment_status"), any(Object[].class));
    }

    @Test
    @DisplayName("a processing failure throws (→ 500) so Stripe redelivers")
    void failurePropagatesAs500() {
        when(jdbc.update(contains("INSERT INTO stripe_events"), eq("evt_1"), anyString())).thenReturn(1);
        when(jdbc.update(contains("UPDATE appointments SET payment_status"), isNull(), eq(55L)))
                .thenThrow(new RuntimeException("db down"));

        assertThatThrownBy(() -> controller.handleWebhook(EVENT, "sig"))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("500");
    }

    @Test
    @DisplayName("an invalid signature is 400 and never touches the DB")
    void invalidSignature() {
        when(payments.verifyWebhookEvent(any(), any())).thenReturn(false);

        ResponseEntity<String> res = controller.handleWebhook(EVENT, "bad");

        assertThat(res.getStatusCode().value()).isEqualTo(400);
        verify(jdbc, never()).update(anyString(), any(Object[].class));
    }
}
