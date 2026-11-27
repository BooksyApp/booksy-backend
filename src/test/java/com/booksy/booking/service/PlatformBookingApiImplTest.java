package com.booksy.booking.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.messaging.simp.SimpMessagingTemplate;

import com.booksy.booking.model.Appointment;
import com.booksy.notification.api.BookingNotification;
import com.booksy.notification.api.BookingNotificationApi;
import com.booksy.notification.api.SalonBookingAlert;

/** A-04: an admin cancellation tells the customer and the salon, with the reason. */
class PlatformBookingApiImplTest {

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final BookingAppointmentService appointments = mock(BookingAppointmentService.class);
    private final SimpMessagingTemplate ws = mock(SimpMessagingTemplate.class);
    private final BookingNotificationApi notifications = mock(BookingNotificationApi.class);
    private final WaitlistService waitlist = mock(WaitlistService.class);
    private final PlatformBookingApiImpl api =
            new PlatformBookingApiImpl(jdbc, appointments, ws, notifications, waitlist);

    @Test
    void cancelNotifiesCustomerAndSalonWithReason() {
        when(appointments.contactDetails(7L)).thenReturn(new String[] {"c@example.com", "+994500000000"});
        when(jdbc.update(anyString(), anyString(), eq(7L))).thenReturn(1);
        Appointment a = new Appointment();
        a.setBusinessId(3L);
        a.setClientName("QA test");
        when(appointments.findById(7L)).thenReturn(a);

        assertThat(api.cancelByPlatform(7L, "  Salon closed  ")).isTrue();

        ArgumentCaptor<BookingNotification> n = ArgumentCaptor.forClass(BookingNotification.class);
        verify(notifications).bookingCancelled(n.capture());
        assertThat(n.getValue().serviceMessage()).isEqualTo("Salon closed");
        assertThat(n.getValue().clientEmail()).isEqualTo("c@example.com");
        ArgumentCaptor<SalonBookingAlert> s = ArgumentCaptor.forClass(SalonBookingAlert.class);
        verify(notifications).salonAlert(s.capture());
        assertThat(s.getValue().kind()).isEqualTo(SalonBookingAlert.CANCELLED);
        assertThat(s.getValue().cancelReason()).isEqualTo("Salon closed");
        verify(ws).convertAndSend(eq("/topic/appointments/3"), any(Object.class));
    }

    @Test
    void closedSalonCancelsEachUpcomingBookingAsTheSalon() {
        when(jdbc.queryForList(anyString(), eq(Long.class), any(Object[].class))).thenReturn(java.util.List.of(7L, 8L));
        when(appointments.contactDetails(anyLong())).thenReturn(new String[] {"c@example.com", null});
        when(jdbc.update(anyString(), anyString(), anyLong())).thenReturn(1);
        Appointment a = new Appointment();
        a.setBusinessId(3L);
        when(appointments.findById(anyLong())).thenReturn(a);

        assertThat(api.cancelUpcomingForClosedSalon(3L, "Salon fəaliyyətini dayandırdı")).isEqualTo(2);

        verify(jdbc, org.mockito.Mockito.times(2)).update(
                org.mockito.ArgumentMatchers.contains("cancelled_by = 'SALON'"), eq("Salon fəaliyyətini dayandırdı"), anyLong());
        verify(notifications, org.mockito.Mockito.times(2)).bookingCancelled(any());
    }

    @Test
    void missingBookingSendsNothing() {
        when(appointments.contactDetails(9L)).thenReturn(new String[] {null, null});
        when(jdbc.update(anyString(), anyString(), eq(9L))).thenReturn(0);
        assertThat(api.cancelByPlatform(9L, "x")).isFalse();
        verify(notifications, never()).bookingCancelled(any());
        verify(notifications, never()).salonAlert(any());
    }
}
