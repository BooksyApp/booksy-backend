package com.booksy.booking.service;

import static org.assertj.core.api.Assertions.assertThat;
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
        when(jdbc.queryForObject(anyString(), eq(Boolean.class), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any()))
                .thenReturn(true);
        UUID v = UUID.randomUUID();
        assertThat(new BookingAppointmentService(jdbc).visitBelongsElsewhere(v, 1L, 7, " A@x.test ")).isTrue();
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc).queryForObject(sql.capture(), eq(Boolean.class), eq(v), eq(1L), eq(7), eq("A@x.test"));
        assertThat(sql.getValue()).contains("business_id <> ?").contains("COALESCE(client_id, -1) <> COALESCE(?, -1)")
                .contains("LOWER(COALESCE(client_email, ''))");
    }
}
