package com.booksy.notification.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import com.booksy.notification.api.BookingNotification;
import com.booksy.notification.api.BookingNotificationApi;
import com.booksy.notification.dto.BookingNotificationEvent;

/**
 * In-process implementation of {@link BookingNotificationApi}. Delegates to
 * {@link NotificationService} off the caller's thread and swallows all errors —
 * a failed email must never roll back a booking.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class BookingNotificationApiImpl implements BookingNotificationApi {

    private final NotificationService notificationService;

    @Override
    @Async
    public void bookingConfirmed(BookingNotification n) {
        send(n, "BOOKING_CONFIRMED");
    }

    @Override
    @Async
    public void bookingCancelled(BookingNotification n) {
        send(n, "BOOKING_CANCELLED");
    }

    @Override
    @Async
    public void visitServiceCancelled(BookingNotification n) {
        send(n, "BOOKING_VISIT_CHANGED");
    }

    @Override
    @Async
    public void bookingRescheduled(BookingNotification n) {
        send(n, "BOOKING_RESCHEDULED");
    }

    @Override
    @Async
    public void bookingReminder(BookingNotification n) {
        send(n, "BOOKING_REMINDER");
    }

    @Override
    @Async
    public void reviewRequested(BookingNotification n) {
        send(n, "REVIEW_REQUEST");
    }

    @Override
    @Async
    public void paymentFailed(BookingNotification n) {
        send(n, "PAYMENT_FAILED");
    }

    @Override
    @Async
    public void waitlistSlotOpened(com.booksy.notification.api.WaitlistNotification n) {
        try {
            notificationService.sendWaitlistNotification(n);
        } catch (Exception ex) {
            log.warn("Waitlist notification for entry {} failed: {}", n.waitlistEntryId(), ex.toString());
        }
    }

    @Override
    @Async
    public void salonAlert(com.booksy.notification.api.SalonBookingAlert a) {
        try {
            notificationService.sendSalonAlert(a);
        } catch (Exception ex) {
            log.warn("Salon alert ({}) for booking {} failed: {}", a.kind(), a.bookingId(), ex.toString());
        }
    }

    private void send(BookingNotification n, String eventType) {
        try {
            notificationService.sendBookingNotification(new BookingNotificationEvent(
                    n.bookingId(),
                    eventType,
                    n.clientEmail(),
                    n.clientName(),
                    n.clientPhone(),
                    n.serviceName(),
                    n.staffName(),
                    n.businessName(),
                    n.appointmentDate() != null ? n.appointmentDate().toString() : null,
                    n.startTime() != null ? n.startTime().toString() : null,
                    n.endTime() != null ? n.endTime().toString() : null,
                    n.price(),
                    n.locale(),
                    n.serviceMessage(),
                    n.visitChange() == null ? null : n.visitChange().cancelledService(),
                    n.visitChange() == null ? null : String.join(" + ", n.visitChange().remainingServices()),
                    n.visitChange() == null || n.visitChange().remainingStart() == null ? null : n.visitChange().remainingStart().toString(),
                    n.visitChange() == null || n.visitChange().remainingEnd() == null ? null : n.visitChange().remainingEnd().toString(),
                    n.visitChange() == null ? null : n.visitChange().remainingTotal(),
                    n.consentFormUrl()));
        } catch (Exception ex) {
            log.warn("Booking notification ({}) for booking {} failed: {}", eventType, n.bookingId(), ex.toString());
        }
    }
}
