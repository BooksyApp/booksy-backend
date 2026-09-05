package com.booksy.booking.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.web.server.ResponseStatusException;

/** #284: calendar sync — subscription tokens and .ics generation. */
class CalendarFeedServiceTest {

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final CalendarFeedService svc = new CalendarFeedService(jdbc);

    @Test
    void getOrCreateTokenReturnsExistingTokenWithoutInsertingANewOne() {
        when(jdbc.queryForList(contains("SELECT token FROM calendar_feed_tokens"), eq(String.class), eq(5L)))
                .thenReturn(List.of("existing-token"));

        String token = svc.getOrCreateToken(5L);

        assertThat(token).isEqualTo("existing-token");
        verify(jdbc, never()).update(contains("INSERT INTO calendar_feed_tokens"), any(), any());
    }

    @Test
    void getOrCreateTokenGeneratesAndPersistsANewOneWhenNoneExists() {
        when(jdbc.queryForList(contains("SELECT token FROM calendar_feed_tokens"), eq(String.class), eq(5L)))
                .thenReturn(List.of());

        String token = svc.getOrCreateToken(5L);

        assertThat(token).isNotBlank();
        verify(jdbc).update(contains("INSERT INTO calendar_feed_tokens"), eq(5L), eq(token));
    }

    @Test
    void unknownTokenIs404NotAServerError() {
        when(jdbc.query(contains("SELECT staff_id FROM calendar_feed_tokens"), any(ResultSetExtractor.class), eq("bad-token")))
                .thenReturn(null);

        assertThatThrownBy(() -> svc.feedForToken("bad-token"))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("404");
    }

    @Test
    void validTokenReturnsAnIcsFeedOfThatStaffsUpcomingAppointments() {
        when(jdbc.query(contains("SELECT staff_id FROM calendar_feed_tokens"), any(ResultSetExtractor.class), eq("good-token")))
                .thenReturn(5L);
        when(jdbc.queryForList(contains("FROM appointments WHERE staff_id = ?"), eq(5L), any(LocalDate.class)))
                .thenReturn(List.of(Map.of(
                        "id", 1L, "service_name", "Cut", "client_name", "Jane",
                        "appointment_date", LocalDate.of(2026, 9, 21),
                        "start_time", LocalTime.of(14, 0), "end_time", LocalTime.of(14, 30))));

        String ics = svc.feedForToken("good-token");

        assertThat(ics).contains("SUMMARY:Cut\r\n", "DESCRIPTION:Client: Jane\r\n");
    }

    @Test
    void customerCanOnlyDownloadTheirOwnAppointment() {
        when(jdbc.queryForMap(contains("FROM appointments WHERE id = ?"), eq(1L)))
                .thenReturn(Map.of("id", 1L, "service_name", "Cut", "client_email", "owner@x.test",
                        "appointment_date", LocalDate.of(2026, 9, 21),
                        "start_time", LocalTime.of(14, 0), "end_time", LocalTime.of(14, 30), "business_id", 1L));

        assertThatThrownBy(() -> svc.icsForCustomerAppointment(1L, "someone-else@x.test"))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("403");

        String ics = svc.icsForCustomerAppointment(1L, "owner@x.test");
        assertThat(ics).contains("SUMMARY:Cut\r\n");
    }
}
