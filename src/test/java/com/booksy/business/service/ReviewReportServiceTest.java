package com.booksy.business.service;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;

class ReviewReportServiceTest {

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final ReviewReportService svc = new ReviewReportService(jdbc);

    @Test
    void unknownReasonRejected() {
        assertThatThrownBy(() -> svc.open(1, 5, "NOPE", null)).isInstanceOf(ResponseStatusException.class);
    }

    @Test
    void otherSalonsReviewRefused() {
        when(jdbc.queryForList("SELECT business_id FROM reviews WHERE id = ?", Long.class, 5L)).thenReturn(List.of(2L));
        assertThatThrownBy(() -> svc.open(1, 5, "SPAM", null)).isInstanceOf(ResponseStatusException.class);
        verify(jdbc, never()).update(any(String.class), any(Object[].class));
    }

    @Test
    void secondOpenCaseConflicts() {
        when(jdbc.queryForList("SELECT business_id FROM reviews WHERE id = ?", Long.class, 5L)).thenReturn(List.of(1L));
        when(jdbc.queryForObject(any(String.class), org.mockito.ArgumentMatchers.eq(Integer.class), any(Object[].class)))
                .thenReturn(1);
        assertThatThrownBy(() -> svc.open(1, 5, "FAKE", "x")).isInstanceOf(ResponseStatusException.class);
    }
}
