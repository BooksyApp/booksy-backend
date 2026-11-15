package com.booksy.notification.dto;

import java.math.BigDecimal;

public record BookingNotificationEvent(
        Long bookingId,
        String eventType,         // BOOKING_CONFIRMED, BOOKING_CANCELLED, BOOKING_UPDATED
        String clientEmail,
        String clientName,
        String clientPhone,
        String serviceName,
        String staffName,
        String businessName,
        String appointmentDate,   // "2024-01-15"
        String startTime,         // "10:00"
        String endTime,           // "11:00"
        BigDecimal price,
        String locale,             // #306: e.g. "en", "es" — null/blank means "en"
        String serviceMessage,     // the salon's note about the service; null when there is none
        String cancelledService,   // partial cancel only: the service that was cancelled
        String remainingServices,  // ... and the ones still booked, "A + B"
        String remainingStart,
        String remainingEnd,
        BigDecimal remainingTotal
) {
    public BookingNotificationEvent(Long bookingId, String eventType, String clientEmail, String clientName,
                                    String clientPhone, String serviceName, String staffName, String businessName,
                                    String appointmentDate, String startTime, String endTime, BigDecimal price,
                                    String locale, String serviceMessage) {
        this(bookingId, eventType, clientEmail, clientName, clientPhone, serviceName, staffName, businessName,
                appointmentDate, startTime, endTime, price, locale, serviceMessage, null, null, null, null, null);
    }

    public BookingNotificationEvent(Long bookingId, String eventType, String clientEmail, String clientName,
                                    String clientPhone, String serviceName, String staffName, String businessName,
                                    String appointmentDate, String startTime, String endTime, BigDecimal price,
                                    String locale) {
        this(bookingId, eventType, clientEmail, clientName, clientPhone, serviceName, staffName, businessName,
                appointmentDate, startTime, endTime, price, locale, null);
    }
}
