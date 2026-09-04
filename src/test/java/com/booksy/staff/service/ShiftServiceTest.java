package com.booksy.staff.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.staff.dto.ShiftCreateRequest;

/** #72: validation/authorization branches moved out of ShiftController. */
class ShiftServiceTest {

    private JdbcTemplate jdbc;
    private ShiftService service;

    @BeforeEach
    void setUp() {
        jdbc = mock(JdbcTemplate.class);
        service = new ShiftService(jdbc);
    }

    private static ShiftCreateRequest req(Long staffId, String date, String start, String end) {
        return new ShiftCreateRequest(staffId, date, null, start, end, null);
    }

    @Test
    void missingStaffIdIs400() {
        assertThatThrownBy(() -> service.create(1L, req(null, "2026-10-01", "09:00", "12:00")))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("400");
    }

    @Test
    void missingDateIs400() {
        assertThatThrownBy(() -> service.create(1L, req(7L, null, "09:00", "12:00")))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("400");
    }

    @Test
    void startNotBeforeEndIs400() {
        assertThatThrownBy(() -> service.create(1L, req(7L, "2026-10-01", "12:00", "09:00")))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("400");
    }

    @Test
    void overlappingShiftIs409() {
        when(jdbc.queryForObject(contains("COUNT(*) FROM shifts"), eq(Integer.class), any(), any(), any(), any()))
                .thenReturn(1);
        assertThatThrownBy(() -> service.create(1L, req(7L, "2026-10-01", "09:00", "12:00")))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("409");
    }

    @Test
    void staffFromAnotherBusinessIs403() {
        when(jdbc.queryForObject(contains("COUNT(*) FROM shifts"), eq(Integer.class), any(), any(), any(), any()))
                .thenReturn(0);
        when(jdbc.query(contains("business_id, is_active FROM staff"), any(ResultSetExtractor.class), eq(7L)))
                .thenReturn(new Object[] {999L, Boolean.TRUE});
        assertThatThrownBy(() -> service.create(1L, req(7L, "2026-10-01", "09:00", "12:00")))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("403");
    }

    @Test
    void unknownStaffIs422() {
        when(jdbc.queryForObject(contains("COUNT(*) FROM shifts"), eq(Integer.class), any(), any(), any(), any()))
                .thenReturn(0);
        when(jdbc.query(contains("business_id, is_active FROM staff"), any(ResultSetExtractor.class), eq(7L)))
                .thenReturn(null);
        assertThatThrownBy(() -> service.create(1L, req(7L, "2026-10-01", "09:00", "12:00")))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("422");
    }

    @Test
    void deactivatedStaffIs422() {
        when(jdbc.queryForObject(contains("COUNT(*) FROM shifts"), eq(Integer.class), any(), any(), any(), any()))
                .thenReturn(0);
        when(jdbc.query(contains("business_id, is_active FROM staff"), any(ResultSetExtractor.class), eq(7L)))
                .thenReturn(new Object[] {1L, Boolean.FALSE});
        assertThatThrownBy(() -> service.create(1L, req(7L, "2026-10-01", "09:00", "12:00")))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("422");
    }

    @Test
    void validShiftIsInsertedAndReturned() {
        when(jdbc.queryForObject(contains("COUNT(*) FROM shifts"), eq(Integer.class), any(), any(), any(), any()))
                .thenReturn(0);
        when(jdbc.query(contains("business_id, is_active FROM staff"), any(ResultSetExtractor.class), eq(7L)))
                .thenReturn(new Object[] {1L, Boolean.TRUE});   // same business, active
        when(jdbc.queryForObject(contains("INSERT INTO shifts"), eq(Long.class),
                any(), any(), any(), any(), any(), any())).thenReturn(55L);
        when(jdbc.queryForList(contains("WHERE s.id = ?"), eq(55L)))
                .thenReturn(List.of(Map.of("id", 55L)));

        Map<String, Object> created = service.create(1L, req(7L, "2026-10-01", "09:00", "12:00"));

        assertThat(created).containsEntry("id", 55L);
    }
}
