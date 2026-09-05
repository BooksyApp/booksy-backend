package com.booksy.notification.service;

import org.springframework.stereotype.Service;

import com.booksy.notification.dto.BookingNotificationEvent;

@Service
public class EmailTemplateService {

    // #246: no hardcoded "$". Amounts render as "12.00 USD"; the code is configurable
    // (a per-business currency would need a notification->business API and is a follow-up).
    @org.springframework.beans.factory.annotation.Value("${notification.currency-code:USD}")
    private String currencyCode = "USD";

    private String money(BookingNotificationEvent e) {
        java.math.BigDecimal amount = e.price() != null ? e.price() : java.math.BigDecimal.ZERO;
        String code = currencyCode != null && !currencyCode.isBlank() ? currencyCode : "USD";
        return "%.2f %s".formatted(amount, code);
    }

    public String bookingConfirmedSubject(BookingNotificationEvent e) {
        return "Booking Confirmed - " + e.serviceName() + " on " + e.appointmentDate();
    }

    public String bookingConfirmedBody(BookingNotificationEvent e) {
        return """
                Hi %s,

                Your appointment has been confirmed!

                Service: %s
                Staff: %s
                Date: %s
                Time: %s - %s
                Price: %s

                Thank you for choosing %s.
                """.formatted(
                e.clientName(),
                e.serviceName(),
                e.staffName() != null ? e.staffName() : "TBD",
                e.appointmentDate(),
                e.startTime(),
                e.endTime(),
                money(e),
                e.businessName() != null ? e.businessName() : "us");
    }

    // #241: pre-appointment reminder — the highest-ROI notification this domain lacks
    // (measurably cuts no-shows), and previously didn't exist in any form.
    public String bookingReminderSubject(BookingNotificationEvent e) {
        return "Reminder: " + e.serviceName() + " tomorrow at " + e.startTime();
    }

    public String bookingReminderBody(BookingNotificationEvent e) {
        return """
                Hi %s,

                This is a reminder about your upcoming appointment.

                Service: %s
                Staff: %s
                Date: %s
                Time: %s - %s

                We look forward to seeing you at %s.
                """.formatted(
                e.clientName(),
                e.serviceName(),
                e.staffName() != null ? e.staffName() : "TBD",
                e.appointmentDate(),
                e.startTime(),
                e.endTime(),
                e.businessName() != null ? e.businessName() : "us");
    }

    public String bookingCancelledSubject(BookingNotificationEvent e) {
        return "Booking Cancelled - " + e.serviceName() + " on " + e.appointmentDate();
    }

    public String bookingCancelledBody(BookingNotificationEvent e) {
        return """
                Hi %s,

                Your appointment has been cancelled.

                Service: %s
                Date: %s
                Time: %s - %s

                Please contact us to reschedule.
                """.formatted(
                e.clientName(),
                e.serviceName(),
                e.appointmentDate(),
                e.startTime(),
                e.endTime());
    }

    public String bookingUpdatedSubject(BookingNotificationEvent e) {
        return "Booking Updated - " + e.serviceName() + " on " + e.appointmentDate();
    }

    public String bookingUpdatedBody(BookingNotificationEvent e) {
        return """
                Hi %s,

                Your appointment has been updated. Here are the new details:

                Service: %s
                Staff: %s
                Date: %s
                Time: %s - %s
                Price: %s

                If this doesn't look right, please contact %s.
                """.formatted(
                e.clientName(),
                e.serviceName(),
                e.staffName() != null ? e.staffName() : "TBD",
                e.appointmentDate(),
                e.startTime(),
                e.endTime(),
                money(e),
                e.businessName() != null ? e.businessName() : "us");
    }

    public String bookingRescheduledSubject(BookingNotificationEvent e) {
        return "Booking Rescheduled - " + e.serviceName() + " now on " + e.appointmentDate();
    }

    public String bookingRescheduledBody(BookingNotificationEvent e) {
        return """
                Hi %s,

                Your appointment has been rescheduled to a new time:

                Service: %s
                Staff: %s
                New date: %s
                New time: %s - %s
                Price: %s

                See you then! If this new time doesn't work, please contact %s.
                """.formatted(
                e.clientName(),
                e.serviceName(),
                e.staffName() != null ? e.staffName() : "TBD",
                e.appointmentDate(),
                e.startTime(),
                e.endTime(),
                money(e),
                e.businessName() != null ? e.businessName() : "us");
    }
}
