package com.booksy.booking.service;

import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.List;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.booksy.booking.model.Appointment;
import com.booksy.booking.repository.AppointmentRepository;
import com.booksy.notification.api.BookingNotification;
import com.booksy.notification.api.BookingNotificationApi;

/**
 * #241: no appointment reminder mechanism existed anywhere — no scheduled job, no
 * reminder event type/template, despite this being one of the highest-ROI features
 * in booking SaaS (measurably cuts no-shows). Runs every 15 minutes, finds
 * appointments starting {@code reminder-hours-before} (default 24h) from now within
 * this run's window, and fires a reminder through the existing (email) notification
 * pipeline — the same {@link BookingNotificationApi} confirmations/cancellations use.
 *
 * <p>SMS/push are a separate, still-open gap (no provider integration exists in this
 * codebase) — this wires up the channel that already works end-to-end rather than
 * leaving the whole feature blocked on a provider decision.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class AppointmentReminderService {

    private final AppointmentRepository appointmentRepository;
    private final BookingNotificationApi bookingNotifications;

    @Value("${booking.reminder-hours-before:24}")
    private int reminderHoursBefore;

    @Value("${booking.reminder-window-minutes:15}")
    private int reminderWindowMinutes;

    @Scheduled(cron = "${booking.reminder-cron:0 */15 * * * *}")
    @Transactional
    public void sendDueReminders() {
        LocalDateTime windowStart = LocalDateTime.now().plusHours(reminderHoursBefore);
        LocalDateTime windowEnd = windowStart.plusMinutes(reminderWindowMinutes);

        // The window can span midnight (e.g. 23:50 -> 00:05) — in that case there are
        // two distinct dates to check, each with its own time sub-range.
        List<Appointment> due;
        if (windowStart.toLocalDate().equals(windowEnd.toLocalDate())) {
            due = appointmentRepository.findNeedingReminderOn(
                    windowStart.toLocalDate(), windowStart.toLocalTime(), windowEnd.toLocalTime());
        } else {
            due = new java.util.ArrayList<>(appointmentRepository.findNeedingReminderOn(
                    windowStart.toLocalDate(), windowStart.toLocalTime(), LocalTime.MAX));
            due.addAll(appointmentRepository.findNeedingReminderOn(
                    windowEnd.toLocalDate(), LocalTime.MIDNIGHT, windowEnd.toLocalTime()));
        }

        if (due.isEmpty()) return;
        log.info("Sending {} appointment reminder(s) for the {}h-ahead window", due.size(), reminderHoursBefore);
        for (Appointment appt : due) {
            sendOne(appt);
        }
    }

    private void sendOne(Appointment appt) {
        try {
            BookingNotification n = new BookingNotification(
                    appt.getId(), appt.getClientEmail(), appt.getClientName(), appt.getClientPhone(),
                    appt.getServiceName(), null, null,
                    appt.getAppointmentDate(), appt.getStartTime(), appt.getEndTime(), appt.getPrice(),
                    appt.getPreferredLocale());
            bookingNotifications.bookingReminder(n);
            appt.setReminderSent(true);
            appointmentRepository.save(appt);
        } catch (Exception e) {
            // A failed reminder must never crash the whole batch or repeat forever —
            // log and move on; it'll simply be missing for this appointment.
            log.warn("Failed to send reminder for appointment {}: {}", appt.getId(), e.toString());
        }
    }
}
