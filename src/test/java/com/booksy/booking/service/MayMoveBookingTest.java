package com.booksy.booking.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

/** m-12: only the booking's own customer or the salon's team may hide its time from the slot list. */
class MayMoveBookingTest {

    @Test
    void ownerOfTheBookingOrTeamMayStrangersMayNot() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        ClientService clients = mock(ClientService.class);
        when(jdbc.queryForObject(contains("FROM appointments"), eq(Boolean.class), anyLong(), anyLong(), anyString()))
                .thenReturn(false);
        when(jdbc.queryForObject(contains("FROM appointments"), eq(Boolean.class), eq(9L), eq(1L), eq("me@x.test")))
                .thenReturn(true);
        when(clients.isTeamMember(1L, "team@x.test")).thenReturn(true);
        CustomerBookingService svc = org.mockito.Mockito.mock(CustomerBookingService.class, org.mockito.Mockito.CALLS_REAL_METHODS);
        org.springframework.test.util.ReflectionTestUtils.setField(svc, "jdbcTemplate", jdbc);
        org.springframework.test.util.ReflectionTestUtils.setField(svc, "clientService", clients);

        assertThat(svc.mayMoveBooking(1, 9, "me@x.test")).isTrue();
        assertThat(svc.mayMoveBooking(1, 9, "team@x.test")).isTrue();
        assertThat(svc.mayMoveBooking(1, 9, "stranger@x.test")).isFalse();
        assertThat(svc.mayMoveBooking(1, 9, null)).isFalse();
    }

    @Test
    void theVisitsLiveRowsAreIgnoredOnlyForSomeoneWhoMayMoveIt() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        ClientService clients = mock(ClientService.class);
        when(jdbc.queryForObject(contains("FROM appointments"), eq(Boolean.class), anyLong(), anyLong(), anyString()))
                .thenReturn(false);
        when(jdbc.queryForObject(contains("FROM appointments"), eq(Boolean.class), eq(9L), eq(1L), eq("me@x.test")))
                .thenReturn(true);
        when(jdbc.queryForList(contains("visit_id"), eq(Long.class), eq(9L), eq(1L)))
                .thenReturn(java.util.List.of(9L, 10L));
        CustomerBookingService svc = org.mockito.Mockito.mock(CustomerBookingService.class, org.mockito.Mockito.CALLS_REAL_METHODS);
        org.springframework.test.util.ReflectionTestUtils.setField(svc, "jdbcTemplate", jdbc);
        org.springframework.test.util.ReflectionTestUtils.setField(svc, "clientService", clients);

        assertThat(svc.ownRowsToIgnore(1, 9, "me@x.test")).containsExactlyInAnyOrder(9L, 10L);
        assertThat(svc.ownRowsToIgnore(1, 9, "stranger@x.test")).isEmpty();   // silently nothing, no error
        assertThat(svc.ownRowsToIgnore(1, 9, null)).isEmpty();
    }
}
