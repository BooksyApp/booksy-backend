package com.booksy.booking.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * #36: total_spent / total_visits counted every appointment row — a no-show client
 * "spent" their full booking price without ever visiting. Both are revenue metrics
 * and must count only COMPLETED appointments; the per-status counters keep counting
 * every row.
 */
class BusinessClientDirectorySpentTest {

    @Test
    @DisplayName("#36: total_spent/total_visits aggregate COMPLETED rows only")
    void spentCountsCompletedOnly() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        BusinessClientDirectory dir = new BusinessClientDirectory(jdbc);

        final Map<String, Object> captured = new java.util.HashMap<>();
        when(jdbc.queryForList(contains("FROM appointments"), eq(8L), eq(8L), any(), any(), any(), eq(8L), eq(8L), any(), any()))
                .thenAnswer(inv -> {
                    captured.put("sql", (String) inv.getArgument(0));
                    return List.of();
                });

        dir.listForBusiness(8L, com.booksy.platform.web.PageBounds.of(null, null));

        String sql = (String) captured.get("sql");
        assertThat(sql)
                // spent: what the till took (falling back to the price), completed visits only
                .contains("FILTER (WHERE k.status = 'COMPLETED')")
                .contains("FROM sales s WHERE s.appointment_id IN (SELECT id FROM keyed)")
                .contains("COUNT(*) FILTER (WHERE k.status = 'COMPLETED')")
                // the per-status counters must still count all rows
                .contains("status = 'CANCELLED'")
                // bookings made with a client id but no typed name are no longer dropped
                .doesNotContain("client_name IS NOT NULL")
                .contains("LEFT JOIN clients c ON c.id = a.client_id");
    }

    @Test
    @DisplayName("#36: dto passthrough keeps the completed-only aggregates")
    void dtoPassthrough() {
        BusinessClientDirectory dir = new BusinessClientDirectory(mock(JdbcTemplate.class));
        Map<String, Object> row = new java.util.HashMap<>();
        row.put("client_id", 5L);
        row.put("client_name", "QA Client");
        row.put("client_phone", "");
        row.put("client_email", "");
        row.put("business_id", 8L);
        row.put("total_visits", 2L);
        row.put("total_spent", new java.math.BigDecimal("200.00"));
        row.put("last_visit_date", java.time.LocalDate.of(2026, 9, 5));
        row.put("pending_appointments", 1L);
        row.put("confirmed_appointments", 0L);
        row.put("completed_appointments", 2L);
        row.put("cancelled_appointments", 1L);

        Map<String, Object> dto = dir.toDto(row, 8L);

        assertThat(dto.get("totalVisits")).isEqualTo(2L);
        assertThat(dto.get("totalSpent")).isEqualTo(new java.math.BigDecimal("200.00"));
        assertThat(dto.get("completedAppointments")).isEqualTo(2L);
        assertThat(dto.get("cancelledAppointments")).isEqualTo(1L);
        assertThat(dto).doesNotContainKey("clientKey"); // insights only on list rows
    }

    @Test
    @DisplayName("list rows carry the server-side insights")
    void dtoInsights() {
        BusinessClientDirectory dir = new BusinessClientDirectory(mock(JdbcTemplate.class));
        Map<String, Object> row = new java.util.HashMap<>();
        row.put("client_id", 0L);
        row.put("client_name", null);
        row.put("client_phone", "+994501112233");
        row.put("client_key", "p:+994501112233");
        row.put("booking_count", 3L);
        row.put("next_visit_date", java.time.LocalDate.of(2026, 12, 1));
        row.put("next_visit_time", java.sql.Time.valueOf("14:30:00"));
        row.put("favourite_master", "Aysel");

        Map<String, Object> dto = dir.toDto(row, 8L);

        assertThat(dto.get("firstName")).isEqualTo("");
        assertThat(dto.get("clientKey")).isEqualTo("p:+994501112233");
        assertThat(dto.get("nextVisitDate")).isEqualTo("2026-12-01");
        assertThat(dto.get("nextVisitTime")).isEqualTo("14:30");
        assertThat(dto.get("favouriteMaster")).isEqualTo("Aysel");
        assertThat(dto.get("bookingCount")).isEqualTo(3L);
    }
}
