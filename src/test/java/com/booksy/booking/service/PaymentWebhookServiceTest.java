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

/** #72: checkout-session DB lookups extracted from PaymentController (webhook path stays covered by PaymentWebhookTest). */
class PaymentWebhookServiceTest {

    private JdbcTemplate jdbc;
    private PaymentService payments;
    private PaymentWebhookService svc;

    @BeforeEach
    void setUp() {
        jdbc = mock(JdbcTemplate.class);
        payments = mock(PaymentService.class);
        svc = new PaymentWebhookService(jdbc, payments);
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
