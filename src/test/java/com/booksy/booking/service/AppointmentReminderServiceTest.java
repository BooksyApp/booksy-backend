package com.booksy.booking.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import com.booksy.booking.model.Appointment;
import com.booksy.booking.repository.AppointmentRepository;
import com.booksy.notification.api.BookingNotification;
import com.booksy.notification.api.BookingNotificationApi;

/** #241: the scheduled reminder job. */
class AppointmentReminderServiceTest {

    private final AppointmentRepository repo = mock(AppointmentRepository.class);
    private final BookingNotificationApi notifications = mock(BookingNotificationApi.class);
    private final AppointmentReminderService svc = new AppointmentReminderService(repo, notifications);

    private Appointment appt(long id) {
        Appointment a = new Appointment();
        a.setId(id);
        a.setClientEmail("cust@x.test");
        a.setClientName("Cust");
        a.setServiceName("Cut");
        a.setAppointmentDate(LocalDate.now().plusDays(1));
        a.setStartTime(LocalTime.of(10, 0));
        a.setEndTime(LocalTime.of(11, 0));
        a.setStatus("CONFIRMED");
        return a;
    }

    @Test
    void sendsAReminderForEachDueAppointmentAndMarksItSent() {
        ReflectionTestUtils.setField(svc, "reminderHoursBefore", 24);
        ReflectionTestUtils.setField(svc, "reminderWindowMinutes", 15);
        Appointment a = appt(1L);
        when(repo.findNeedingReminderOn(any(), any(), any())).thenReturn(List.of(a)).thenReturn(List.of());

        svc.sendDueReminders();

        verify(notifications).bookingReminder(any(BookingNotification.class));
        verify(repo).save(a);
        assertThat(a.isReminderSent()).isTrue();
    }

    @Test
    void noDueAppointmentsSendsNothing() {
        ReflectionTestUtils.setField(svc, "reminderHoursBefore", 24);
        ReflectionTestUtils.setField(svc, "reminderWindowMinutes", 15);
        when(repo.findNeedingReminderOn(any(), any(), any())).thenReturn(List.of());

        svc.sendDueReminders();

        verify(notifications, never()).bookingReminder(any());
        verify(repo, never()).save(any());
    }

    @Test
    void aFailedReminderDoesNotBlockTheRestOfTheBatch() {
        ReflectionTestUtils.setField(svc, "reminderHoursBefore", 24);
        ReflectionTestUtils.setField(svc, "reminderWindowMinutes", 15);
        Appointment ok = appt(1L);
        Appointment bad = appt(2L);
        when(repo.findNeedingReminderOn(any(), any(), any()))
                .thenReturn(List.of(bad, ok));
        org.mockito.Mockito.doThrow(new RuntimeException("smtp down"))
                .doNothing()
                .when(notifications).bookingReminder(any());

        svc.sendDueReminders();

        verify(notifications, times(2)).bookingReminder(any());
        // Only the appointment whose notification succeeded gets marked sent.
        verify(repo).save(ok);
        verify(repo, never()).save(bad);
    }
}
