package com.booksy.booking.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.payment.api.CommissionApi;

/** #72: checkout-session DB lookups extracted from PaymentController (webhook path stays covered by PaymentWebhookTest). */
class PaymentWebhookServiceTest {

    private JdbcTemplate jdbc;
    private PaymentService payments;
    private PaymentWebhookService svc;

    @BeforeEach
    void setUp() {
        jdbc = mock(JdbcTemplate.class);
        payments = mock(PaymentService.class);
        svc = new PaymentWebhookService(jdbc, payments, mock(CommissionApi.class),
                mock(com.booksy.booking.service.PaymentRecoveryService.class),
                mock(com.booksy.payment.api.StripeConnectApi.class),
                mock(com.booksy.growth.api.PromotionApi.class),
                mock(OnlinePurchaseWebhook.class),
                mock(com.booksy.subscription.api.BillingPurchaseApi.class));
    }

    @Test
    void unknownBookingIs404() {
        when(jdbc.queryForMap(contains("FROM appointments WHERE id = ?"), anyLong()))
                .thenThrow(new EmptyResultDataAccessException(1));

        assertThatThrownBy(() -> svc.createCheckout(7L, "s", "c"))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("404");
    }

    @Test
    void zeroPriceSkipsStripe() {
        when(jdbc.queryForMap(contains("FROM appointments WHERE id = ?"), eq(7L)))
                .thenReturn(Map.of("price", BigDecimal.ZERO, "client_email", "a@b.c", "business_id", 1));

        Map<String, String> out = svc.createCheckout(7L, "s", "c");

        assertThat(out).containsEntry("checkoutUrl", "no-payment-required").containsEntry("paymentRequired", "false");
        verify(payments, never()).createCheckoutSession(anyLong(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void stripeWebhookRecordsASaleAndCommissionLikeAPosConfirmationWould() {
        // #240: a Stripe-paid appointment used to only get payment_status=PAID — no
        // `sales` row, so it was invisible in Sales/Analytics and earned no commission,
        // unlike a POS/manual confirmation of the exact same appointment.
        java.util.Map<String, Object> appt = new java.util.HashMap<>();
        appt.put("business_id", 9);
        appt.put("staff_id", 3);
        appt.put("service_id", 5);
        appt.put("service_name", "Haircut");
        appt.put("price", new BigDecimal("80.00"));
        appt.put("client_id", null);
        appt.put("client_name", "Casey");
        appt.put("client_phone", null);
        appt.put("client_email", null);

        when(jdbc.queryForObject(contains("SELECT EXISTS"), eq(Boolean.class), eq(55L))).thenReturn(false);
        when(jdbc.queryForMap(contains("FROM appointments WHERE id = ?"), eq(55L))).thenReturn(appt);
        when(jdbc.queryForObject(contains("INSERT INTO sales"), eq(Long.class), any(Object[].class))).thenReturn(42L);
        com.booksy.payment.api.CommissionApi commissions = mock(com.booksy.payment.api.CommissionApi.class);
        svc = new PaymentWebhookService(jdbc, payments, commissions,
                mock(com.booksy.booking.service.PaymentRecoveryService.class),
                mock(com.booksy.payment.api.StripeConnectApi.class),
                mock(com.booksy.growth.api.PromotionApi.class),
                mock(OnlinePurchaseWebhook.class),
                mock(com.booksy.subscription.api.BillingPurchaseApi.class));

        svc.recordSaleForStripePayment(55L);

        verify(jdbc).update(contains("INSERT INTO sale_items"), eq(42L), eq(5L), eq("Haircut"),
                eq(new BigDecimal("80.00")), eq(new BigDecimal("80.00")));
        verify(commissions).recordSaleCommissions(eq(9L), eq(42L), eq(55L),
                eq(java.util.List.of(new com.booksy.payment.api.CommissionApi.SaleLine(3L, 5L, null, new BigDecimal("80.00")))));
    }

    @Test
    void stripeWebhookSkipsRecordingASecondSaleForTheSameAppointment() {
        // Idempotency guard: never double-record a sale for the same appointment.
        when(jdbc.queryForObject(contains("SELECT EXISTS"), eq(Boolean.class), eq(55L))).thenReturn(true);

        svc.recordSaleForStripePayment(55L);

        verify(jdbc, never()).queryForMap(contains("FROM appointments WHERE id = ?"), eq(55L));
        verify(jdbc, never()).update(contains("INSERT INTO sale_items"), any(Object[].class));
    }

    @Test
    void resolvesBusinessCurrencyAndCallsStripe() {
        when(jdbc.queryForMap(contains("FROM appointments WHERE id = ?"), eq(7L)))
                .thenReturn(Map.of("price", new BigDecimal("20.00"), "client_email", "a@b.c", "business_id", 9));
        when(jdbc.queryForObject(contains("SELECT currency FROM businesses"), eq(String.class), any()))
                .thenReturn("EUR");
        when(payments.createCheckoutSession(eq(7L), eq(9L), any(), eq("eur"), anyString(), anyString(), anyString()))
                .thenReturn("https://stripe/x");

        Map<String, String> out = svc.createCheckout(7L, "s", "c");

        assertThat(out).containsEntry("checkoutUrl", "https://stripe/x");
    }
}
