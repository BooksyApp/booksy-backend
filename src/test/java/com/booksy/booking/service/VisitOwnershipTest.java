package com.booksy.booking.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;

/** Review R-7: a visitId joins only a visit of the same salon AND the same client. */
class VisitOwnershipTest {

    @Test
    void anotherClientsVisitCountsAsElsewhere() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForObject(anyString(), eq(Boolean.class), any(Object[].class))).thenReturn(true);
        UUID v = UUID.randomUUID();
        assertThat(new BookingAppointmentService(jdbc, new com.booksy.platform.audit.AuditLogService(jdbc), new ConsentFormService(jdbc, null)).visitBelongsElsewhere(v, 1L, 7, " A@x.test ", "Ann", "555")).isTrue();
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<Object[]> args = ArgumentCaptor.forClass(Object[].class);
        verify(jdbc).queryForObject(sql.capture(), eq(Boolean.class), args.capture());
        assertThat(args.getValue()).containsExactly(v, 1L, 7, "A@x.test", "Ann", "555");
        assertThat(sql.getValue()).contains("business_id <> ?").contains("COALESCE(client_id, -1) <> COALESCE(?, -1)")
                .contains("LOWER(COALESCE(client_email, ''))");
    }

    /** A typed client (no id in the request) must still join its own visit: the server stored an id on the first service. */
    @Test
    void typedClientWithoutIdIsComparedByEmailNameAndPhoneNotById() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForObject(anyString(), eq(Boolean.class), any(Object[].class))).thenReturn(false);
        UUID v = UUID.randomUUID();
        new BookingAppointmentService(jdbc, new com.booksy.platform.audit.AuditLogService(jdbc), new ConsentFormService(jdbc, null)).visitBelongsElsewhere(v, 1L, null, null, "Ann", "555");
        ArgumentCaptor<Object[]> args = ArgumentCaptor.forClass(Object[].class);
        verify(jdbc).queryForObject(anyString(), eq(Boolean.class), args.capture());
        assertThat(args.getValue()).containsExactly(v, 1L, null, "Ann", "555");
    }

    /** R-7b: two walk-ins with no id/email are told apart by name and phone. */
    @Test
    void anonymousWalkInsAreComparedByNameAndPhone() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForObject(anyString(), eq(Boolean.class), any(Object[].class))).thenReturn(false);
        new BookingAppointmentService(jdbc, new com.booksy.platform.audit.AuditLogService(jdbc), new ConsentFormService(jdbc, null)).visitBelongsElsewhere(UUID.randomUUID(), 1L, null, null, "Ann", null);
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc).queryForObject(sql.capture(), eq(Boolean.class), any(Object[].class));
        assertThat(sql.getValue()).contains("COALESCE(client_email, '') = ''").doesNotContain("client_id")
                .contains("LOWER(TRIM(COALESCE(client_name, '')))").contains("client_phone");
    }
}
