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
    private final com.booksy.notification.api.NotificationSettingsApi notificationSettings;
    private final org.springframework.jdbc.core.JdbcTemplate jdbc;

    @Value("${booking.reminder-hours-before:24}")
    private int reminderHoursBefore;

    @Value("${booking.reminder-window-minutes:15}")
    private int reminderWindowMinutes;

    @Scheduled(cron = "${booking.reminder-cron:0 */15 * * * *}")
    @net.javacrumbs.shedlock.spring.annotation.SchedulerLock(name = "appointmentReminders", lockAtMostFor = "PT10M", lockAtLeastFor = "PT1M")
    @Transactional
    public void sendDueReminders() {
        // Salons choose their own lead time now (Setup > Notifications). Rather than
        // widening the query to a week and filtering in memory, the same windowed query
        // runs once per lead time actually in use — normally one or two values.
        for (int hours : leadTimesInUse()) {
            sendForLeadTime(hours);
        }
    }

    /** Every distinct reminder lead time configured, plus the default for salons with none. */
    private java.util.Set<Integer> leadTimesInUse() {
        java.util.Set<Integer> hours = new java.util.LinkedHashSet<>();
        hours.add(reminderHoursBefore);
        try {
            hours.addAll(jdbc.queryForList(
                    "SELECT DISTINCT reminder_hours_before FROM business_notification_settings "
                    + "WHERE reminder_hours_before IS NOT NULL", Integer.class));
        } catch (Exception e) {
            // No settings table or a query error: everyone keeps the default, which is
            // what happened before this was configurable.
            log.debug("Reminder lead-time lookup failed: {}", e.toString());
        }
        return hours;
    }

    /** Overridable in tests; production reads the real (UTC) instant. */
    java.time.Clock clock = java.time.Clock.systemUTC();

    /**
     * LR-09: appointment times are salon-local, the server runs UTC. One window per zone
     * in use, each measured from "now" in that zone — a single UTC window reminded Baku
     * (UTC+4) customers 28 hours ahead instead of 24.
     */
    private java.util.Set<java.time.ZoneId> zonesInUse() {
        java.util.Set<java.time.ZoneId> zones = new java.util.LinkedHashSet<>();
        try {
            for (String tz : jdbc.queryForList("SELECT DISTINCT timezone FROM businesses", String.class)) {
                zones.add(SalonClock.parseZone(tz));
            }
        } catch (Exception e) {
            log.debug("Reminder zone lookup failed: {}", e.toString());
        }
        if (zones.isEmpty()) zones.add(SalonClock.MARKET_DEFAULT);
        return zones;
    }

    private void sendForLeadTime(int hoursAhead) {
        java.util.Map<Long, java.time.ZoneId> zoneByBusiness = new java.util.HashMap<>();
        for (java.time.ZoneId zone : zonesInUse()) {
            LocalDateTime[] window = SalonClock.reminderWindow(zone, clock, hoursAhead, reminderWindowMinutes);
            for (Appointment appt : dueBetween(window[0], window[1])) {
                // Only salons in this zone: another zone's appointment at the same wall-clock
                // time is due at a different instant.
                java.time.ZoneId own = zoneByBusiness.computeIfAbsent(
                        appt.getBusinessId(), id -> SalonClock.zoneOf(jdbc, id));
                if (!own.equals(zone)) continue;
                // Only for salons that chose this lead time. Without the check a salon on 48h
                // would also be caught by the 24h pass and its customers reminded twice.
                if (notificationSettings.reminderHoursBefore(appt.getBusinessId()) != hoursAhead) continue;
                sendOne(appt);
            }
        }
    }

    /** Appointments not yet reminded that start in the salon-local [start, end) window. */
    private List<Appointment> dueBetween(LocalDateTime windowStart, LocalDateTime windowEnd) {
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
        if (!due.isEmpty()) log.info("{} appointment(s) in reminder window {}..{}", due.size(), windowStart, windowEnd);
        return due;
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
