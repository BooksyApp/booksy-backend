package com.booksy.booking.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClient;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.Map;

@Service
@RequiredArgsConstructor
@Slf4j
public class NotificationClient {

    private final com.booksy.notification.service.NotificationService notificationService;

    public void notifyBookingConfirmed(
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
            BigDecimal price) {
        notificationService.sendBookingNotification(buildEvent(bookingId, "BOOKING_CONFIRMED", clientEmail, clientName, clientPhone,
                serviceName, staffName, businessName, appointmentDate, startTime, endTime, price));
    }

    public void notifyBookingCancelled(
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
            BigDecimal price) {
        notificationService.sendBookingNotification(buildEvent(bookingId, "BOOKING_CANCELLED", clientEmail, clientName, clientPhone,
                serviceName, staffName, businessName, appointmentDate, startTime, endTime, price));
    }

    private com.booksy.notification.dto.BookingNotificationEvent buildEvent(
            Long bookingId,
            String eventType,
            String clientEmail,
            String clientName,
            String clientPhone,
            String serviceName,
            String staffName,
            String businessName,
            LocalDate appointmentDate,
            LocalTime startTime,
            LocalTime endTime,
            BigDecimal price) {
        return new com.booksy.notification.dto.BookingNotificationEvent(
                bookingId,
                eventType,
                clientEmail,
                clientName,
                clientPhone,
                serviceName,
                staffName,
                businessName,
                appointmentDate != null ? appointmentDate.toString() : "",
                startTime != null ? startTime.toString() : "",
                endTime != null ? endTime.toString() : "",
                price
        );
    }
}
