package com.booksy.business.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.business.api.BusinessBookingRulesApi;
import com.booksy.business.dto.BusinessSettingsDto;
import com.booksy.business.dto.BusinessSettingsUpdateRequest;

/** #292: settings read/update + the BusinessBookingRulesApi read. */
class BusinessSettingsServiceTest {

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final BusinessSettingsService svc = new BusinessSettingsService(jdbc);

    @SuppressWarnings("unchecked")
    private void stubGet() {
        when(jdbc.queryForObject(contains("FROM businesses WHERE id = ?"), any(RowMapper.class), anyLong()))
                .thenReturn(new BusinessSettingsDto(1L, null, null, null, 0, 365, true, false));
    }

    @Test
    void updateCoalescesAndReturnsFreshRow() {
        stubGet();
        svc.update(1L, new BusinessSettingsUpdateRequest(null, "#00FF00", "glow", 120, null, null, true));
        verify(jdbc).update(contains("min_lead_time_minutes = COALESCE(?"),
                eq(null), eq("#00FF00"), eq("glow"), eq(120), eq(null), eq(null), eq(true), eq(1L));
    }

    @Test
    void duplicateSlugIs409() {
        stubGet();
        when(jdbc.update(contains("UPDATE businesses SET"), any(Object[].class)))
                .thenThrow(new DuplicateKeyException("uq_businesses_booking_slug"));
        assertThatThrownBy(() -> svc.update(1L,
                new BusinessSettingsUpdateRequest(null, null, "taken", null, null, null, null)))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("409");
    }

    @Test
    @SuppressWarnings("unchecked")
    void rulesFallsBackToDefaultsWhenRowMissing() {
        when(jdbc.query(contains("min_lead_time_minutes, max_advance_days"), any(ResultSetExtractor.class), anyLong()))
                .thenAnswer(i -> ((ResultSetExtractor<Object>) i.getArgument(1)).extractData(emptyRs()));
        BusinessBookingRulesApi.BookingRules r = svc.rules(99L);
        assertThat(r.minLeadTimeMinutes()).isZero();
        assertThat(r.maxAdvanceDays()).isEqualTo(365);
        assertThat(r.allowOnlineBooking()).isTrue();
    }

    private static java.sql.ResultSet emptyRs() throws java.sql.SQLException {
        java.sql.ResultSet rs = mock(java.sql.ResultSet.class);
        when(rs.next()).thenReturn(false);
        return rs;
    }
}
