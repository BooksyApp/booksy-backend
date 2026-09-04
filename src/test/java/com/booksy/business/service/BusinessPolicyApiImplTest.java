package com.booksy.business.service;

import java.math.BigDecimal;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;

import com.booksy.business.api.BusinessPolicyApi.CancellationPolicy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** #244 / #308: effective deposit percent + windowed cancellation fee. */
class BusinessPolicyApiImplTest {

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final BusinessPolicyApiImpl svc = new BusinessPolicyApiImpl(jdbc);

    @Test
    @SuppressWarnings("unchecked")
    void serviceOverrideBeatsBusinessDefault() {
        when(jdbc.query(contains("FROM services"), any(ResultSetExtractor.class), eq(9L), eq(1L)))
                .thenReturn(new BigDecimal("30"));
        assertThat(svc.depositPercent(1L, 9L)).isEqualByComparingTo("30");
    }

    @Test
    @SuppressWarnings("unchecked")
    void fallsBackToBusinessThenZero() {
        when(jdbc.query(contains("FROM services"), any(ResultSetExtractor.class), any(), any())).thenReturn(null);
        when(jdbc.query(contains("deposit_percent FROM businesses"), any(ResultSetExtractor.class), eq(1L)))
                .thenReturn(new BigDecimal("10"));
        assertThat(svc.depositPercent(1L, 9L)).isEqualByComparingTo("10");

        when(jdbc.query(contains("deposit_percent FROM businesses"), any(ResultSetExtractor.class), eq(2L)))
                .thenReturn(null);
        assertThat(svc.depositPercent(2L, null)).isEqualByComparingTo("0");
    }

    @Test
    @SuppressWarnings("unchecked")
    void cancellationFeeOnlyInsideTheWindow() {
        when(jdbc.query(contains("cancellation_window_hours"), any(ResultSetExtractor.class), eq(1L)))
                .thenReturn(new CancellationPolicy(24, new BigDecimal("15.00")));

        assertThat(svc.cancellationFee(1L, 5)).isEqualByComparingTo("15.00");   // 5h before → inside 24h
        assertThat(svc.cancellationFee(1L, 48)).isEqualByComparingTo("0");      // 48h before → outside
    }

    @Test
    @SuppressWarnings("unchecked")
    void zeroWindowMeansNoPolicy() {
        when(jdbc.query(contains("cancellation_window_hours"), any(ResultSetExtractor.class), eq(1L)))
                .thenReturn(new CancellationPolicy(0, BigDecimal.ZERO));
        assertThat(svc.cancellationFee(1L, 0)).isEqualByComparingTo("0");
    }
}
