package com.booksy.growth;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import com.booksy.growth.service.NoShowGuardService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** #307: online-booking block once recent no-shows reach the threshold. */
class NoShowGuardServiceTest {

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final NoShowGuardService guard = new NoShowGuardService(jdbc);

    @Test
    void blockedAtThreshold() {
        when(jdbc.queryForObject(contains("status = 'NO_SHOW'"), eq(Integer.class), any(), any(), any()))
                .thenReturn(NoShowGuardService.THRESHOLD);

        assertThat(guard.blocked(1L, "x@y.test")).isTrue();
        assertThat(guard.eligibility(1L, "x@y.test")).containsEntry("blocked", true);
    }

    @Test
    void notBlockedBelowThreshold() {
        when(jdbc.queryForObject(contains("status = 'NO_SHOW'"), eq(Integer.class), any(), any(), any()))
                .thenReturn(NoShowGuardService.THRESHOLD - 1);

        assertThat(guard.blocked(1L, "x@y.test")).isFalse();
    }

    @Test
    void blankEmailIsNeverBlocked() {
        assertThat(guard.recentNoShowCount(1L, "  ")).isZero();
        assertThat(guard.blocked(1L, null)).isFalse();
    }
}
