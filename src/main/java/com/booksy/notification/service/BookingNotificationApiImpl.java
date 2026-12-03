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
    private final SalonPushService salonPush;
    private final org.springframework.jdbc.core.JdbcTemplate jdbc;

    @Override
    @Async
    public void bookingConfirmed(BookingNotification n) {
        send(n, "BOOKING_CONFIRMED");
    }

    @Override
    @Async
    public void bookingPending(BookingNotification n) {
        send(n, "BOOKING_PENDING");
    }

    @Override
    @Async
    public void bookingDeclined(BookingNotification n) {
        send(n, "BOOKING_DECLINED");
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
        pushPaymentFailed(n);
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
        // Push first: whoever's phone took it gets no email; everyone else (no app, push failed, push off) does.
        java.util.Set<String> pushed = pushSalonAlert(a);
        try {
            notificationService.sendSalonAlert(a, pushed);
        } catch (Exception ex) {
            log.warn("Salon alert ({}) for booking {} failed: {}", a.kind(), a.bookingId(), ex.toString());
        }
    }

    /** The same event as a push + inbox entry for the owner and the booked specialist (Azerbaijani, the salon-facing language). */
    private java.util.Set<String> pushSalonAlert(com.booksy.notification.api.SalonBookingAlert a) {
        try {
            String kind = a.kind() == null ? com.booksy.notification.api.SalonBookingAlert.NEW : a.kind();
            String type;
            String title;
            switch (kind) {
                case com.booksy.notification.api.SalonBookingAlert.CANCELLED -> { type = com.booksy.notification.api.SalonPushApi.BOOKING_CANCELLED; title = "Rezerv ləğv edildi"; }
                case com.booksy.notification.api.SalonBookingAlert.RESCHEDULED -> { type = com.booksy.notification.api.SalonPushApi.BOOKING_RESCHEDULED; title = "Rezervin vaxtı dəyişdi"; }
                case com.booksy.notification.api.SalonBookingAlert.PENDING -> { type = com.booksy.notification.api.SalonPushApi.BOOKING_NEW; title = "Yeni rezerv təsdiq gözləyir"; }
                case com.booksy.notification.api.SalonBookingAlert.LATE -> { type = com.booksy.notification.api.SalonPushApi.BOOKING_LATE; title = "Müştəri gecikir"; }
                default -> { type = com.booksy.notification.api.SalonPushApi.BOOKING_NEW; title = "Yeni rezerv"; }
            }
            String when = a.date() == null ? "" : a.date() + (a.start() == null ? "" : " " + a.start().toString().substring(0, 5));
            String body = java.util.stream.Stream.of(a.clientName(), a.serviceName(), when).filter(s -> s != null && !s.isBlank())
                    .collect(java.util.stream.Collectors.joining(" · "));
            return salonPush.notifyTeamNow(a.businessId(), a.staffId(), type, title, body,
                    java.util.Map.of("bookingId", String.valueOf(a.bookingId()), "route", "/booking/" + a.bookingId(),
                            "action", com.booksy.notification.api.SalonBookingAlert.PENDING.equals(kind) ? "confirm" : "view"));
        } catch (Exception ex) {
            log.warn("Salon push for booking {} failed: {}", a.bookingId(), ex.toString());
            return java.util.Set.of();
        }
    }

    private void pushPaymentFailed(BookingNotification n) {
        try {
            if (n.bookingId() == null) return;
            java.util.List<java.util.Map<String, Object>> r = jdbc.queryForList("SELECT business_id, staff_id FROM appointments WHERE id = ?", n.bookingId());
            if (r.isEmpty()) return;
            long biz = ((Number) r.get(0).get("business_id")).longValue();
            Long staff = r.get(0).get("staff_id") instanceof Number s ? s.longValue() : null;
            salonPush.notifyTeam(biz, staff, com.booksy.notification.api.SalonPushApi.PAYMENT, "Ödəniş alınmadı",
                    java.util.stream.Stream.of(n.clientName(), n.serviceName()).filter(s -> s != null && !s.isBlank()).collect(java.util.stream.Collectors.joining(" · ")),
                    java.util.Map.of("bookingId", String.valueOf(n.bookingId()), "route", "/booking/" + n.bookingId()));
        } catch (Exception ex) {
            log.warn("Payment push for booking {} failed: {}", n.bookingId(), ex.toString());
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
                    n.consentFormUrl(),
                    n.selfService()));
        } catch (Exception ex) {
            log.warn("Booking notification ({}) for booking {} failed: {}", eventType, n.bookingId(), ex.toString());
        }
    }
}
