package com.booksy.notification.service;

import java.util.Locale;

import lombok.RequiredArgsConstructor;
import org.springframework.context.MessageSource;
import org.springframework.stereotype.Service;

import com.booksy.notification.dto.BookingNotificationEvent;
import com.booksy.util.LocaleSupport;

/**
 * #306: renders every client-facing template through {@link MessageSource}
 * (backed by {@code messages.properties} / {@code messages_es.properties}) instead of
 * hardcoded English text, so a new locale is a translation file, not a code change.
 */
@Service
@RequiredArgsConstructor
public class EmailTemplateService {

    private final MessageSource messageSource;

    // #246: no hardcoded "$". Amounts render as "12.00 USD"; the code is configurable
    // (a per-business currency would need a notification->business API and is a follow-up).
    @org.springframework.beans.factory.annotation.Value("${notification.currency-code:USD}")
    private String currencyCode = "USD";

    private String money(BookingNotificationEvent e) {
        java.math.BigDecimal amount = e.price() != null ? e.price() : java.math.BigDecimal.ZERO;
        String code = currencyCode != null && !currencyCode.isBlank() ? currencyCode : "USD";
        return "%.2f %s".formatted(amount, code);
    }

    private Locale locale(BookingNotificationEvent e) {
        return Locale.forLanguageTag(LocaleSupport.normalize(e.locale()));
    }

    private String msg(Locale locale, String key, Object... args) {
        return messageSource.getMessage(key, args, locale);
    }

    private String tbd(Locale locale) {
        return msg(locale, "common.tbd");
    }

    private String us(Locale locale) {
        return msg(locale, "common.us");
    }

    public String bookingConfirmedSubject(BookingNotificationEvent e) {
        Locale l = locale(e);
        return msg(l, "booking.confirmed.subject", e.serviceName(), e.appointmentDate());
    }

    public String bookingConfirmedBody(BookingNotificationEvent e) {
        Locale l = locale(e);
        return msg(l, "booking.confirmed.body",
                e.clientName(),
                e.serviceName(),
                e.staffName() != null ? e.staffName() : tbd(l),
                e.appointmentDate(),
                e.startTime(),
                e.endTime(),
                money(e),
                e.businessName() != null ? e.businessName() : us(l));
    }

    // #241: pre-appointment reminder — the highest-ROI notification this domain lacks
    // (measurably cuts no-shows), and previously didn't exist in any form.
    public String bookingReminderSubject(BookingNotificationEvent e) {
        Locale l = locale(e);
        return msg(l, "booking.reminder.subject", e.serviceName(), e.startTime());
    }

    /** salon-hub: asking a customer who has been and paid to say how it went. */
    public String reviewRequestSubject(BookingNotificationEvent e) {
        Locale l = locale(e);
        return msg(l, "review.request.subject", e.serviceName(), e.businessName());
    }

    public String reviewRequestBody(BookingNotificationEvent e) {
        Locale l = locale(e);
        return msg(l, "review.request.body",
                e.clientName(), e.businessName(), e.serviceName(), e.appointmentDate());
    }

    public String paymentFailedSubject(BookingNotificationEvent e) {
        Locale l = locale(e);
        return msg(l, "payment.failed.subject", e.businessName());
    }

    public String paymentFailedBody(BookingNotificationEvent e) {
        Locale l = locale(e);
        return msg(l, "payment.failed.body",
                e.clientName(),
                e.serviceName(),
                e.businessName(),
                e.appointmentDate(),
                e.startTime());
    }

    public String bookingReminderBody(BookingNotificationEvent e) {
        Locale l = locale(e);
        return msg(l, "booking.reminder.body",
                e.clientName(),
                e.serviceName(),
                e.staffName() != null ? e.staffName() : tbd(l),
                e.appointmentDate(),
                e.startTime(),
                e.endTime(),
                e.businessName() != null ? e.businessName() : us(l));
    }

    public String bookingCancelledSubject(BookingNotificationEvent e) {
        Locale l = locale(e);
        return msg(l, "booking.cancelled.subject", e.serviceName(), e.appointmentDate());
    }

    public String bookingCancelledBody(BookingNotificationEvent e) {
        Locale l = locale(e);
        return msg(l, "booking.cancelled.body",
                e.clientName(),
                e.serviceName(),
                e.appointmentDate(),
                e.startTime(),
                e.endTime());
    }

    public String bookingUpdatedSubject(BookingNotificationEvent e) {
        Locale l = locale(e);
        return msg(l, "booking.updated.subject", e.serviceName(), e.appointmentDate());
    }

    public String bookingUpdatedBody(BookingNotificationEvent e) {
        Locale l = locale(e);
        return msg(l, "booking.updated.body",
                e.clientName(),
                e.serviceName(),
                e.staffName() != null ? e.staffName() : tbd(l),
                e.appointmentDate(),
                e.startTime(),
                e.endTime(),
                money(e),
                e.businessName() != null ? e.businessName() : us(l));
    }

    public String bookingRescheduledSubject(BookingNotificationEvent e) {
        Locale l = locale(e);
        return msg(l, "booking.rescheduled.subject", e.serviceName(), e.appointmentDate());
    }

    public String bookingRescheduledBody(BookingNotificationEvent e) {
        Locale l = locale(e);
        return msg(l, "booking.rescheduled.body",
                e.clientName(),
                e.serviceName(),
                e.staffName() != null ? e.staffName() : tbd(l),
                e.appointmentDate(),
                e.startTime(),
                e.endTime(),
                money(e),
                e.businessName() != null ? e.businessName() : us(l));
    }
}
