package com.booksy.booking.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

class OwnerBranchReportServiceTest {

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final AnalyticsService analytics = mock(AnalyticsService.class);
    private final OwnerBranchReportService service = new OwnerBranchReportService(jdbc, analytics);

    @Test
    void comparesOnlyTheOwnersSalonsUsingExistingAnalytics() {
        when(jdbc.queryForList(anyString(), eq(7L))).thenReturn(List.of(
                Map.of("id", 1, "name", "Center"),
                Map.of("id", 2, "name", "Port")));
        when(analytics.getOverview(anyInt(), any(), any(), anyString())).thenReturn(Map.of(
                "totalRevenue", 500, "totalBookings", 10, "newClients", 3, "averageTicket", 50));
        when(analytics.getBookings(anyInt(), any(), any(), anyString())).thenReturn(Map.of(
                "cancelledBookings", 1L, "noShowBookings", 2L));

        List<Map<String, Object>> rows = service.compare(7L, LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 30), "Asia/Baku");

        assertThat(rows).hasSize(2);
        assertThat(rows.get(0)).containsEntry("name", "Center").containsEntry("revenue", 500)
                .containsEntry("cancellations", 1L).containsEntry("noShows", 2L);
        verify(analytics).getOverview(1, LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 30), "Asia/Baku");
        verify(analytics).getOverview(eq(2), any(), any(), anyString());
    }

    @Test
    void anAccountWithNoOwnedSalonGetsNothingAndNoAnalytics() {
        when(jdbc.queryForList(anyString(), anyLong())).thenReturn(List.of());

        assertThat(service.compare(99L, null, null, "UTC")).isEmpty();
        verify(analytics, never()).getOverview(anyInt(), any(), any(), anyString());
    }
}
