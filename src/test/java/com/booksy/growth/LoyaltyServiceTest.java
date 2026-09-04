package com.booksy.growth;

import java.math.BigDecimal;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.growth.service.LoyaltyService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** #300: loyalty earn / redeem maths and guards. */
class LoyaltyServiceTest {

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final LoyaltyService loyalty = new LoyaltyService(jdbc);

    @SuppressWarnings("unchecked")
    private void stubAccount(long id, long balance) {
        // accountId(): SELECT id ... returns id
        when(jdbc.query(contains("SELECT id FROM loyalty_accounts"), any(ResultSetExtractor.class), any(), any()))
                .thenReturn(id);
        // balance(): SELECT points_balance ...
        when(jdbc.query(contains("points_balance FROM loyalty_accounts"), any(ResultSetExtractor.class), any(), any()))
                .thenReturn(balance);
    }

    @Test
    @SuppressWarnings("unchecked")
    void earnUsesDefaultRateOnePerUnitAndFloorsTheAmount() {
        stubAccount(10L, 0L);
        when(jdbc.query(contains("loyalty_points_per_unit"), any(ResultSetExtractor.class), any()))
                .thenReturn(null); // no override -> default 1

        long pts = loyalty.earn(1L, 2L, new BigDecimal("42.90"), 5L, null);

        assertThat(pts).isEqualTo(42L);
        verify(jdbc).update(contains("INSERT INTO loyalty_ledger"), eq(10L), eq(42L), eq("EARN_SALE"), eq(5L), eq(null));
        verify(jdbc).update(contains("points_balance = points_balance + ?"), eq(42L), eq(10L));
    }

    @Test
    void earnIsZeroForNonPositiveAmount() {
        assertThat(loyalty.earn(1L, 2L, BigDecimal.ZERO, null, null)).isZero();
        assertThat(loyalty.earn(1L, 2L, null, null, null)).isZero();
    }

    @Test
    void redeemConvertsAtHundredPointsPerUnit() {
        stubAccount(10L, 500L);

        BigDecimal discount = loyalty.redeem(1L, 2L, 250L);

        assertThat(discount).isEqualByComparingTo("2.50");
        verify(jdbc).update(contains("INSERT INTO loyalty_ledger"), eq(10L), eq(-250L), eq("REDEEM"), eq(null), eq(null));
    }

    @Test
    void redeemRejectsInsufficientBalance() {
        stubAccount(10L, 100L);

        assertThatThrownBy(() -> loyalty.redeem(1L, 2L, 250L))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("Not enough points");
    }
}
