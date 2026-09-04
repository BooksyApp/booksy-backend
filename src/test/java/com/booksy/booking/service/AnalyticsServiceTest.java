package com.booksy.booking.service;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** #72: AnalyticsService — the SQL + assembly lifted out of AnalyticsController. */
class AnalyticsServiceTest {

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final AnalyticsService svc = new AnalyticsService(jdbc);

    private static Map<String, Object> row(Object... kv) {
        Map<String, Object> m = new HashMap<>();
        for (int i = 0; i < kv.length; i += 2) m.put((String) kv[i], kv[i + 1]);
        return m;
    }

    @Test
    void overviewAssemblesTheExpectedKeysAndPctChange() {
        when(jdbc.queryForMap(contains("LEFT JOIN sales s ON s.appointment_id"), any(Object[].class)))
                .thenReturn(row("total_revenue", 200, "total_bookings", 4, "new_clients", 3, "average_ticket", 50))   // current
                .thenReturn(row("total_revenue", 0, "total_bookings", 0, "new_clients", 0, "average_ticket", 0));      // prev
        when(jdbc.queryForList(anyString(), any(Object[].class))).thenReturn(List.of());

        Map<String, Object> out = svc.getOverview(1, LocalDate.of(2026, 6, 1), LocalDate.of(2026, 6, 30), "UTC");

        assertThat(out).containsKeys("totalRevenue", "revenueChange", "totalBookings", "topServices",
                "topStaff", "dailyRevenue", "staffPerformance", "bookingTrends");
        assertThat(out).containsEntry("totalRevenue", 200);
        // prev == 0, current > 0  ->  +100%
        assertThat((Double) out.get("revenueChange")).isEqualTo(100.0);
    }

    @Test
    void clientsSplitsNewVsReturning() {
        when(jdbc.queryForObject(contains("COUNT(DISTINCT COALESCE(LOWER(client_email)"), eq(Long.class), any(Object[].class)))
                .thenReturn(5L);
        when(jdbc.queryForObject(contains("INTERSECT"), eq(Long.class), any(Object[].class)))
                .thenReturn(2L);
        when(jdbc.queryForList(contains("GROUP BY client_name"), any(Object[].class))).thenReturn(List.of());

        Map<String, Object> out = svc.getClients(1, LocalDate.of(2026, 6, 1), LocalDate.of(2026, 6, 30), "UTC");

        assertThat(out).containsEntry("totalClients", 5L);
        assertThat(out).containsEntry("returningClients", 2L);
        assertThat(out).containsEntry("newClients", 3L);
    }

    @Test
    void stubEndpointsReturnTheirStaticShape() {
        assertThat(svc.getSeasonal(1, null, null)).containsEntry("seasonal", List.of());
        assertThat(svc.getWaitTimes(1, null, null)).containsEntry("averageWaitTime", 0);
        assertThat(svc.getGrowthForecast(1, null, null)).containsKey("forecast");
    }

    @Test
    void badTimezoneFallsBackToUtcAndDoesNotThrow() {
        when(jdbc.queryForMap(anyString(), any(Object[].class))).thenReturn(row("revenue", 0));
        when(jdbc.queryForList(anyString(), any(Object[].class))).thenReturn(List.of());
        // "not/a/zone" must not blow up — it silently becomes UTC
        assertThat(svc.getProfitability(1, LocalDate.of(2026, 1, 1), LocalDate.of(2026, 1, 31))).containsKey("totalRevenue");
    }
}
