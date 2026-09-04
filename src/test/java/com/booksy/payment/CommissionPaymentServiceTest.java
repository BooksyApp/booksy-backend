package com.booksy.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.payment.dto.CommissionPaymentRequest;

/**
 * #17 (salon-hub): commissions.payment_id referenced a payments table that never
 * existed — recording a payout to a staff member had no backend at all, and the
 * manager UI's Commissions tab crashed trying to read from it.
 */
class CommissionPaymentServiceTest {

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final CommissionPaymentService service = new CommissionPaymentService(jdbc);

    @Test
    void createPaymentSettlesTheGivenCommissions() {
        when(jdbc.queryForObject(anyString(), eq(Long.class), any(Object[].class))).thenReturn(9L);
        when(jdbc.queryForList(anyString(), eq(9L))).thenReturn(List.of(Map.of("id", 9L, "status", "PROCESSED")));

        CommissionPaymentRequest req = new CommissionPaymentRequest(
                3L, 1L, new BigDecimal("8.00"), "CASH", LocalDate.of(2026, 9, 4),
                null, null, List.of(101L, 102L), null, null);

        Map<String, Object> created = service.createPayment(req);

        assertThat(created).containsEntry("id", 9L);
        verify(jdbc).update(
                org.mockito.ArgumentMatchers.contains("UPDATE commissions SET status = 'PAID'"),
                eq(9L), eq(101L), eq(3L), eq(1L));
        verify(jdbc).update(
                org.mockito.ArgumentMatchers.contains("UPDATE commissions SET status = 'PAID'"),
                eq(9L), eq(102L), eq(3L), eq(1L));
    }

    @Test
    void createPaymentWithNoCommissionIdsSettlesNothing() {
        when(jdbc.queryForObject(anyString(), eq(Long.class), any(Object[].class))).thenReturn(10L);
        when(jdbc.queryForList(anyString(), eq(10L))).thenReturn(List.of(Map.of("id", 10L)));

        CommissionPaymentRequest req = new CommissionPaymentRequest(
                3L, 1L, new BigDecimal("5.00"), null, null, null, null, null, null, null);

        service.createPayment(req);

        verify(jdbc, never()).update(
                org.mockito.ArgumentMatchers.contains("UPDATE commissions"), any(), any(), any(), any());
    }

    @Test
    void cancelPaymentRevertsSettledCommissionsToPending() {
        when(jdbc.update(anyString(), eq(11L))).thenReturn(1);
        when(jdbc.queryForList(anyString(), eq(11L))).thenReturn(List.of(Map.of("id", 11L, "status", "CANCELLED")));

        Map<String, Object> result = service.cancelPayment(11L);

        assertThat(result).containsEntry("status", "CANCELLED");
        verify(jdbc).update(
                org.mockito.ArgumentMatchers.contains("SET status = 'PENDING', payment_id = NULL"),
                eq(11L));
    }

    @Test
    void cancelUnknownPaymentIs404() {
        when(jdbc.update(anyString(), eq(999L))).thenReturn(0);

        assertThatThrownBy(() -> service.cancelPayment(999L))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("404");
    }

    @Test
    void updateStatusOnUnknownPaymentIs404() {
        when(jdbc.update(anyString(), any(), eq(999L))).thenReturn(0);

        assertThatThrownBy(() -> service.updateStatus(999L, "PROCESSED"))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("404");
    }
}
