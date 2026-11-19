package com.booksy.booking.service;

import java.time.LocalDateTime;
import java.util.List;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.booksy.booking.model.Appointment;
import com.booksy.booking.repository.AppointmentRepository;
import com.booksy.notification.api.BookingNotification;
import com.booksy.notification.api.BookingNotificationApi;

/**
 * #302: deposit enforcement. Booking creation auto-confirms the slot and creates a
 * Stripe Checkout session for JUST the required deposit, flipping the appointment to
 * PENDING_DEPOSIT ({@link CustomerBookingService#createDepositCheckout}). This job is
 * what actually <i>enforces</i> the deposit: an appointment whose deposit was never
 * paid within the configured window is auto-cancelled, so the slot is freed for
 * someone willing to pay — the whole point of deposit-based no-show protection
 * (the standard Fresha/Booksy behaviour this feature closes).
 *
 * <p>Runs every 5 minutes by default; window and cadence are overridable via
 * {@code booking.deposit-enforcement-window-minutes} and {@code booking.deposit-enforcement-cron}.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class DepositEnforcementService {

    private final AppointmentRepository appointmentRepository;
    private final SimpMessagingTemplate messagingTemplate;

    /** UUID phase 2 live-calendar push (public-id topics); null only in unit tests. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private AppointmentTopics appointmentTopics;
    private final BookingNotificationApi bookingNotifications;
    private final WaitlistService waitlistService;

    @Value("${booking.deposit-enforcement-window-minutes:120}")
    private int depositWindowMinutes;

    @Scheduled(cron = "${booking.deposit-enforcement-cron:0 */5 * * * *}")
    @net.javacrumbs.shedlock.spring.annotation.SchedulerLock(name = "depositEnforcement", lockAtMostFor = "PT10M", lockAtLeastFor = "PT1M")
    @Transactional
    public void cancelBookingsWithUnpaidDeposits() {
        LocalDateTime cutoff = LocalDateTime.now().minusMinutes(depositWindowMinutes);
        List<Appointment> expired = appointmentRepository.findUnpaidDepositsExpiredBefore(cutoff);
        if (expired.isEmpty()) {
            return;
        }
        log.info("Deposit enforcement: cancelling {} booking(s) whose deposit stayed unpaid for > {} minutes",
                expired.size(), depositWindowMinutes);
        for (Appointment appt : expired) {
            try {
                cancelOne(appt);
            } catch (Exception e) {
                // One bad row must never stop the batch — log and keep going; the next
                // run simply re-picks it (the query is not a one-shot).
                log.error("Deposit enforcement failed for booking {}: {}", appt.getId(), e.toString());
            }
        }
    }

    private void cancelOne(Appointment appt) {
        BookingStateMachine.assertCanTransition(appt.getStatus(), "CANCELLED");
        appt.setStatus("CANCELLED");
        appointmentRepository.save(appt);
        log.info("Deposit enforcement: cancelled booking {} (deposit {} was never paid)",
                appt.getId(), appt.getDepositAmount());

        broadcast(appt);
        notifyCancelled(appt);
        // #279: this auto-cancellation just freed a slot for this business/service/date —
        // tell anyone waiting for exactly that. Same hook the customer cancel uses.
        waitlistService.onSlotFreed(appt.getBusinessId(), appt.getServiceId(), appt.getAppointmentDate(),
                appt.getStaffId(), appt.getStartTime());
    }

    /**
     * Push the cancellation to the dashboard's live calendar over the same topics the
     * admin BookingController publishes to, so the freed slot disappears without a refresh.
     */
    private void broadcast(Appointment appt) {
        if (appointmentTopics != null) appointmentTopics.publish(appt);
        else com.booksy.booking.service.AppointmentTopics.legacy(messagingTemplate, appt);
    }

    /** Fire the same booking-cancelled notification the manual cancel path sends. */
    private void notifyCancelled(Appointment appt) {
        try {
            BookingNotification n = new BookingNotification(
                    appt.getId(), appt.getClientEmail(), appt.getClientName(), null,
                    appt.getServiceName(), null, null,
                    appt.getAppointmentDate(), appt.getStartTime(), appt.getEndTime(), appt.getPrice(),
                    appt.getPreferredLocale());
            bookingNotifications.bookingCancelled(n);
        } catch (Exception e) {
            // Notifications are fire-and-forget by contract; a failure never re-raises here.
            log.warn("Failed to notify cancellation for deposit-enforced booking {}: {}",
                    appt.getId(), e.toString());
        }
    }
}
