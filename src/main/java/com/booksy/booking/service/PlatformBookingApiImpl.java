package com.booksy.booking.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import com.booksy.booking.api.PlatformBookingApi;
import com.booksy.booking.model.Appointment;
import com.booksy.notification.api.BookingNotification;
import com.booksy.notification.api.BookingNotificationApi;
import com.booksy.notification.api.SalonBookingAlert;

/** A-04: the admin's cancellation, with the salon cancellation's side effects. */
@Service
@RequiredArgsConstructor
@Slf4j
public class PlatformBookingApiImpl implements PlatformBookingApi {

    private final JdbcTemplate jdbc;
    private final BookingAppointmentService appointments;
    private final SimpMessagingTemplate messagingTemplate;

    /** UUID phase 2 live-calendar push (public-id topics); null only in unit tests. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private AppointmentTopics appointmentTopics;
    /** LR-09: "upcoming" is measured on the salon's clock; null only in unit tests. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.booksy.business.api.BusinessBookingRulesApi bookingRules;

    private final BookingNotificationApi bookingNotifications;
    private final WaitlistService waitlistService;

    @Override
    @Transactional
    public boolean cancelByPlatform(long bookingId, String reason) {
        return cancel(bookingId, reason, "PLATFORM");
    }

    @Override
    @Transactional
    public int cancelUpcomingForClosedSalon(long businessId, String reason) {
        java.time.ZoneId zone = java.time.ZoneId.of("Asia/Baku");
        try {
            if (bookingRules != null) zone = bookingRules.zone(businessId);
        } catch (Exception e) {
            // The market's zone: a few hours' error decides only whether today's earlier slots count.
        }
        java.time.LocalDateTime now = java.time.LocalDateTime.now(zone);
        java.util.List<Long> ids = jdbc.queryForList("SELECT id FROM appointments WHERE business_id = ? "
                + "AND status IN ('PENDING', 'CONFIRMED') "
                + "AND (appointment_date > ? OR (appointment_date = ? AND start_time > ?)) ORDER BY id",
                Long.class, businessId, now.toLocalDate(), now.toLocalDate(), now.toLocalTime());
        int n = 0;
        for (Long id : ids) {
            if (cancel(id, reason, "SALON")) n++;
        }
        return n;
    }

    /** @param by a constant of this class ('PLATFORM' or 'SALON'), never caller input */
    private boolean cancel(long bookingId, String reason, String by) {
        String said = reason == null || reason.isBlank()
                ? null : reason.trim().substring(0, Math.min(reason.trim().length(), 500));
        String[] contact = appointments.contactDetails(bookingId);
        int n = jdbc.update("UPDATE appointments SET status = 'CANCELLED', cancelled_at = NOW(), "
                + "cancelled_by = '" + by + "', cancellation_note = ?, updated_at = NOW() WHERE id = ?",
                said, bookingId);
        if (n == 0) {
            return false;
        }
        Appointment appt = appointments.findById(bookingId);
        if (appt == null) {
            return true;
        }
        appt.setStatus("CANCELLED");
        try {
            if (appointmentTopics != null) appointmentTopics.publish(appt);
            else com.booksy.booking.service.AppointmentTopics.legacy(messagingTemplate, appt);
        } catch (Exception e) {
            log.warn("Live calendar push failed for platform-cancelled booking {}: {}", bookingId, e.toString());
        }
        BookingNotification customer = new BookingNotification(
                bookingId, contact[0], appt.getClientName(), contact[1],
                appt.getServiceName(), null, null,
                appt.getAppointmentDate(), appt.getStartTime(), appt.getEndTime(),
                appt.getPrice(), appt.getPreferredLocale(), said);
        SalonBookingAlert salon = new SalonBookingAlert(
                bookingId, appt.getBusinessId(), SalonBookingAlert.CANCELLED, appt.getClientName(),
                appt.getServiceName(), appt.getStaffId(), appt.getAppointmentDate(), appt.getStartTime(),
                appt.getEndTime(), appt.getPrice(), said);
        afterCommit(() -> {
            safely(() -> bookingNotifications.bookingCancelled(customer), bookingId);
            safely(() -> bookingNotifications.salonAlert(salon), bookingId);
            safely(() -> waitlistService.onSlotFreed(
                    appt.getBusinessId(), appt.getServiceId(), appt.getAppointmentDate(),
                    appt.getStaffId(), appt.getStartTime()), bookingId);
        });
        return true;
    }

    private static void safely(Runnable r, long bookingId) {
        try {
            r.run();
        } catch (Exception e) {
            log.warn("Platform cancellation side effect failed for booking {}: {}", bookingId, e.toString());
        }
    }

    private static void afterCommit(Runnable r) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    r.run();
                }
            });
        } else {
            r.run();
        }
    }
}
