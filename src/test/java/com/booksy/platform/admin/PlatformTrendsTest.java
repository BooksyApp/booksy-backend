package com.booksy.platform.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;

/** The admin dashboard's daily series: bounded window, zero-filled rows passed through. */
class PlatformTrendsTest {

    @Test
    void windowIsClampedBetweenAWeekAndAYear() {
        assertThat(PlatformAdminService.clampTrendDays(null)).isEqualTo(30);
        assertThat(PlatformAdminService.clampTrendDays(1)).isEqualTo(7);
        assertThat(PlatformAdminService.clampTrendDays(90)).isEqualTo(90);
        assertThat(PlatformAdminService.clampTrendDays(100000)).isEqualTo(365);
    }

    @Test
    void trendsReturnsTheClampedWindowAndTheRows() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        List<Map<String, Object>> rows = List.of(Map.of("day", "2026-11-19", "bookings", 0L, "customers", 0L, "businesses", 0L));
        when(jdbc.queryForList(anyString(), eq(365))).thenReturn(rows);
        PlatformAdminService svc = mock(PlatformAdminService.class, org.mockito.Mockito.CALLS_REAL_METHODS);
        ReflectionTestUtils.setField(svc, "jdbc", jdbc);

        Map<String, Object> out = svc.trends(5000);

        assertThat(out.get("days")).isEqualTo(365);
        assertThat(out.get("series")).isEqualTo(rows);
        verify(jdbc).queryForList(anyString(), eq(365));
    }
}
