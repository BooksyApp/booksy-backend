package com.booksy.booking.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;

import com.booksy.notification.api.BookingNotification;
import com.booksy.notification.api.BookingNotificationApi;

/** Review R-5: a hub visit whose last service never arrived still gets its confirmation. */
class HeldVisitConfirmationSweepTest {

    @Test
    void sendsTheHeldConfirmationForAStalledVisit() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        BookingNotificationApi api = mock(BookingNotificationApi.class);
        when(jdbc.queryForList(anyString())).thenReturn(List.of(Map.of(
                "id", 41L, "client_email", "c@x.test", "client_name", "C", "service_name", "Cut",
                "appointment_date", java.sql.Date.valueOf("2026-11-20"),
                "start_time", java.sql.Time.valueOf("10:00:00"), "end_time", java.sql.Time.valueOf("10:45:00"))));
        new HeldVisitConfirmationSweep(jdbc, api, mock(ConsentFormService.class)).sweep();
        ArgumentCaptor<BookingNotification> n = ArgumentCaptor.forClass(BookingNotification.class);
        verify(api).bookingConfirmed(n.capture());
        assertThat(n.getValue().bookingId()).isEqualTo(41L);
        assertThat(n.getValue().clientEmail()).isEqualTo("c@x.test");
    }

    @Test
    void onlyStalledUnconfirmedLiveVisitsAreSelected() {
        assertThat(HeldVisitConfirmationSweep.SQL)
                .contains("a.status NOT IN ('CANCELLED', 'PENDING')")
                .contains("INTERVAL '10 minutes'")
                .contains("n.type = 'BOOKING_CONFIRMED'")
                .contains("DISTINCT ON (a.visit_id)");
    }
}
