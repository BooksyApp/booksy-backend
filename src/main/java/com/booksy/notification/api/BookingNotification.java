package com.booksy.notification.api;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalTime;

/** Everything the notification module needs to render a booking confirmed/cancelled message. */
public record BookingNotification(
        Long bookingId,
        String clientEmail,
        String clientName,
        String clientPhone,
        String serviceName,
        String staffName,
        String businessName,
        LocalDate appointmentDate,
        LocalTime startTime,
        LocalTime endTime,
        BigDecimal price,
        String locale,   // #306: e.g. "en", "es" — null/blank means "en"
        /** The salon's own note about the service, sent with the confirmation. Null when there is none. */
        String serviceMessage,
        /** Set when one service of a multi-service visit was cancelled and the rest stands. */
        VisitChange visitChange,
        /** FG-W4-02: the signed consent-form link for this visit, when its service has a form. Null otherwise. */
        String consentFormUrl,
        /** The customer made this change themselves (self-service): e-mail only, no push to their own phone. */
        boolean selfService
) {
    public BookingNotification(Long bookingId, String clientEmail, String clientName, String clientPhone,
                               String serviceName, String staffName, String businessName,
                               LocalDate appointmentDate, LocalTime startTime, LocalTime endTime,
                               BigDecimal price, String locale, String serviceMessage, VisitChange visitChange,
                               String consentFormUrl) {
        this(bookingId, clientEmail, clientName, clientPhone, serviceName, staffName, businessName,
                appointmentDate, startTime, endTime, price, locale, serviceMessage, visitChange, consentFormUrl, false);
    }

    public BookingNotification byCustomer() {
        return new BookingNotification(bookingId, clientEmail, clientName, clientPhone, serviceName, staffName, businessName,
                appointmentDate, startTime, endTime, price, locale, serviceMessage, visitChange, consentFormUrl, true);
    }

    /** What is left of a visit after the salon cancelled one of its services. */
    public record VisitChange(String cancelledService, java.util.List<String> remainingServices,
                              LocalTime remainingStart, LocalTime remainingEnd, BigDecimal remainingTotal) {}

    public BookingNotification(Long bookingId, String clientEmail, String clientName, String clientPhone,
                               String serviceName, String staffName, String businessName,
                               LocalDate appointmentDate, LocalTime startTime, LocalTime endTime,
                               BigDecimal price, String locale, String serviceMessage, VisitChange visitChange) {
        this(bookingId, clientEmail, clientName, clientPhone, serviceName, staffName, businessName,
                appointmentDate, startTime, endTime, price, locale, serviceMessage, visitChange, null);
    }

    public BookingNotification(Long bookingId, String clientEmail, String clientName, String clientPhone,
                               String serviceName, String staffName, String businessName,
                               LocalDate appointmentDate, LocalTime startTime, LocalTime endTime,
                               BigDecimal price, String locale, String serviceMessage) {
        this(bookingId, clientEmail, clientName, clientPhone, serviceName, staffName, businessName,
                appointmentDate, startTime, endTime, price, locale, serviceMessage, null, null);
    }

    public BookingNotification(Long bookingId, String clientEmail, String clientName, String clientPhone,
                               String serviceName, String staffName, String businessName,
                               LocalDate appointmentDate, LocalTime startTime, LocalTime endTime,
                               BigDecimal price, String locale) {
        this(bookingId, clientEmail, clientName, clientPhone, serviceName, staffName, businessName,
                appointmentDate, startTime, endTime, price, locale, null, null, null);
    }
}
