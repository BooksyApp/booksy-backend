package com.booksy.booking.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import com.booksy.payment.api.CommissionApi;

/** #61: a replayed POST /api/payment-confirmation with the same Idempotency-Key must not create a second sale. */
class PaymentConfirmationIdempotencyTest {

    private JdbcTemplate jdbc;
    private PaymentConfirmationController controller;

    @BeforeEach
    void setUp() {
        jdbc = mock(JdbcTemplate.class);
        controller = new PaymentConfirmationController(
                new com.booksy.booking.service.PaymentConfirmationService(jdbc, mock(CommissionApi.class),
                        mock(com.booksy.booking.service.WalkInAppointmentLinker.class),
                        mock(com.booksy.growth.api.PromoApi.class),
                        mock(com.booksy.growth.api.StoredValueApi.class),
                        mock(com.booksy.growth.api.LoyaltyApi.class),
                        new com.booksy.platform.money.TaxService(jdbc),
                        mock(com.booksy.booking.service.ClientBalanceService.class)));
        when(jdbc.queryForObject(contains("FROM services WHERE id = ? AND business_id = ?"), eq(BigDecimal.class), any(), any()))
                .thenReturn(new BigDecimal("20.00"));
        when(jdbc.queryForObject(contains("INSERT INTO sales"), eq(Long.class), any(Object[].class)))
                .thenReturn(7L);
    }

    private Map<String, Object> body() {
        Map<String, Object> b = new HashMap<>();
        b.put("businessId", 1);
        Map<String, Object> item = new HashMap<>();
        item.put("serviceId", 3);
        item.put("quantity", 1);
        b.put("items", List.of(item));
        return b;
    }

    @Test
    @DisplayName("first call with a key records the sale; a replay returns it without a second INSERT")
    void replayReturnsSameSale() {
        // first call claims the key
        when(jdbc.update(contains("INSERT INTO payment_confirmations"), eq("k-1"), any())).thenReturn(1);
        Map<String, Object> first = controller.confirmPayment(body(), "k-1");
        assertThat(first.get("saleId")).isEqualTo(7L);
        verify(jdbc).queryForObject(contains("INSERT INTO sales"), eq(Long.class), any(Object[].class));

        // replay: the key already exists (0 rows), prior result is returned
        when(jdbc.update(contains("INSERT INTO payment_confirmations"), eq("k-1"), any())).thenReturn(0);
        Map<String, Object> prior = new HashMap<>();
        prior.put("sale_id", 7L);
        prior.put("total_amount", new BigDecimal("20.00"));
        prior.put("business_id", 1L);
        when(jdbc.queryForMap(contains("SELECT sale_id, total_amount"), eq("k-1"))).thenReturn(prior);

        org.mockito.Mockito.clearInvocations(jdbc);
        Map<String, Object> replay = controller.confirmPayment(body(), "k-1");

        assertThat(replay.get("saleId")).isEqualTo(7L);
        assertThat(replay.get("message").toString()).contains("idempotent");
        verify(jdbc, never()).queryForObject(contains("INSERT INTO sales"), eq(Long.class), any(Object[].class));
    }

    @Test
    @DisplayName("no key → no idempotency table access, sale is created")
    void noKeyStillWorks() {
        Map<String, Object> res = controller.confirmPayment(body(), null);
        assertThat(res.get("saleId")).isEqualTo(7L);
        verify(jdbc, never()).update(contains("INSERT INTO payment_confirmations"), any(), any());
    }
}
