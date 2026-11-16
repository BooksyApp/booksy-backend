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
    // The lead time is per business now; the default answer keeps these tests about
    // windowing rather than about settings.
    private final com.booksy.notification.api.NotificationSettingsApi settings =
            org.mockito.Mockito.mock(com.booksy.notification.api.NotificationSettingsApi.class);
    private final org.springframework.jdbc.core.JdbcTemplate jdbc =
            org.mockito.Mockito.mock(org.springframework.jdbc.core.JdbcTemplate.class);

    private final AppointmentReminderService svc = new AppointmentReminderService(repo, notifications, settings, jdbc);

    /** Noon in Baku: the 24 h window (12:00-12:15 tomorrow) never crosses midnight. */
    private static final java.time.Instant NOON_BAKU = java.time.Instant.parse("2026-11-20T08:00:00Z");

    {
        // The real clock made these tests flaky: near salon-local midnight the window spans two
        // dates, the repository is asked twice and every stubbed appointment comes back twice.
        svc.clock = java.time.Clock.fixed(NOON_BAKU, java.time.ZoneOffset.UTC);
    }

    private Appointment appt(long id) {
        Appointment a = new Appointment();
        a.setId(id);
        a.setClientEmail("cust@x.test");
        a.setClientName("Cust");
        a.setServiceName("Cut");
        a.setAppointmentDate(LocalDate.of(2026, 11, 21));
        a.setStartTime(LocalTime.of(10, 0));
        a.setEndTime(LocalTime.of(11, 0));
        a.setStatus("CONFIRMED");
        return a;
    }

    @Test
    void sendsAReminderForEachDueAppointmentAndMarksItSent() {
        ReflectionTestUtils.setField(svc, "reminderHoursBefore", 24);
        ReflectionTestUtils.setField(svc, "reminderWindowMinutes", 15);
        org.mockito.Mockito.when(settings.reminderHoursBefore(org.mockito.ArgumentMatchers.anyLong()))
                .thenReturn(24);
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
        org.mockito.Mockito.when(settings.reminderHoursBefore(org.mockito.ArgumentMatchers.anyLong()))
                .thenReturn(24);
        when(repo.findNeedingReminderOn(any(), any(), any())).thenReturn(List.of());

        svc.sendDueReminders();

        verify(notifications, never()).bookingReminder(any());
        verify(repo, never()).save(any());
    }

    @Test
    void aFailedReminderDoesNotBlockTheRestOfTheBatch() {
        ReflectionTestUtils.setField(svc, "reminderHoursBefore", 24);
        ReflectionTestUtils.setField(svc, "reminderWindowMinutes", 15);
        org.mockito.Mockito.when(settings.reminderHoursBefore(org.mockito.ArgumentMatchers.anyLong()))
                .thenReturn(24);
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

    @Test
    void aWindowAcrossSalonMidnightAsksForBothDates() {
        // 19:55 UTC = 23:55 in Baku; the 24 h window is 23:55 tomorrow .. 00:10 the day after.
        svc.clock = java.time.Clock.fixed(java.time.Instant.parse("2026-11-20T19:55:00Z"), java.time.ZoneOffset.UTC);
        ReflectionTestUtils.setField(svc, "reminderHoursBefore", 24);
        ReflectionTestUtils.setField(svc, "reminderWindowMinutes", 15);
        when(repo.findNeedingReminderOn(any(), any(), any())).thenReturn(List.of());

        svc.sendDueReminders();

        verify(repo).findNeedingReminderOn(LocalDate.of(2026, 11, 21), LocalTime.of(23, 55), LocalTime.MAX);
        verify(repo).findNeedingReminderOn(LocalDate.of(2026, 11, 22), LocalTime.MIDNIGHT, LocalTime.of(0, 10));
    }

    private void catchUpCandidate(Appointment a, java.time.LocalDateTime createdUtc) {
        ReflectionTestUtils.setField(svc, "reminderHoursBefore", 24);
        ReflectionTestUtils.setField(svc, "reminderWindowMinutes", 15);
        when(settings.reminderHoursBefore(org.mockito.ArgumentMatchers.anyLong())).thenReturn(24);
        when(repo.findNeedingReminderOn(any(), any(), any())).thenReturn(List.of());
        // Noon in Baku: the catch-up range is 14:00 today .. 12:00 tomorrow.
        when(repo.findNeedingReminderOn(LocalDate.of(2026, 11, 21), LocalTime.MIDNIGHT, LocalTime.of(12, 0)))
                .thenReturn(List.of(a));
        when(jdbc.queryForList(org.mockito.ArgumentMatchers.contains("SELECT created_at"),
                org.mockito.ArgumentMatchers.eq(java.sql.Timestamp.class), org.mockito.ArgumentMatchers.<Object[]>any()))
                .thenReturn(List.of(java.sql.Timestamp.valueOf(createdUtc)));
    }

    @Test
    void aMissedReminderIsCaughtUpOnce() { // review R-6
        Appointment a = appt(5L);
        a.setStartTime(LocalTime.of(8, 0)); // tomorrow 08:00 Baku: its 24 h reminder was due today 08:00
        catchUpCandidate(a, java.time.LocalDateTime.of(2026, 11, 18, 9, 0));

        svc.sendDueReminders();

        verify(notifications).bookingReminder(any(BookingNotification.class));
        assertThat(a.isReminderSent()).isTrue();
    }

    @Test
    void aBookingMadeInsideTheLeadTimeIsNotCaughtUp() { // review R-6
        Appointment a = appt(6L);
        a.setStartTime(LocalTime.of(8, 0));
        catchUpCandidate(a, java.time.LocalDateTime.of(2026, 11, 20, 7, 30)); // booked 11:30 Baku today

        svc.sendDueReminders();

        verify(notifications, never()).bookingReminder(any());
    }
}
