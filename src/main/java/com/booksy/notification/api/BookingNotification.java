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
        String locale   // #306: e.g. "en", "es" — null/blank means "en"
) {
}
