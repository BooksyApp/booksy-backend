package com.booksy.notification.controller;

import java.util.List;
import java.util.Map;

import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import com.booksy.notification.dto.BookingNotificationEvent;
import com.booksy.notification.dto.NotificationResult;
import com.booksy.notification.repository.NotificationLogRepository;
import com.booksy.notification.service.NotificationService;

@RestController
@RequestMapping("/api/notifications")
@RequiredArgsConstructor
public class NotificationController {

    private final NotificationService notificationService;
    private final NotificationLogRepository logRepository;
    private final com.booksy.booking.api.BookingRefs bookingRefs;
    private final com.fasterxml.jackson.databind.ObjectMapper objectMapper;

    @PostMapping("/booking-event")
    public NotificationResult handleBookingEvent(@RequestBody BookingNotificationEvent event) {
        // The consent link is only ever set in-process; never take it from the request body.
        return notificationService.sendBookingNotification(new com.booksy.notification.dto.BookingNotificationEvent(
                event.bookingId(), event.eventType(), event.clientEmail(), event.clientName(), event.clientPhone(),
                event.serviceName(), event.staffName(), event.businessName(), event.appointmentDate(),
                event.startTime(), event.endTime(), event.price(), event.locale(), event.serviceMessage(),
                event.cancelledService(), event.remainingServices(), event.remainingStart(), event.remainingEnd(),
                event.remainingTotal(), null));
    }

    @GetMapping("/booking/{bookingId}")
    public List<Map<String, Object>> getByBooking(@PathVariable("bookingId") String bookingRef) {
        long internalId = bookingRefs.resolve(bookingRef);
        java.util.UUID publicId = bookingRefs.publicIdOf(internalId);
        return logRepository.findByBookingId(internalId).stream().map(log -> {
            Map<String, Object> row = new java.util.LinkedHashMap<>(objectMapper.convertValue(log,
                    new com.fasterxml.jackson.core.type.TypeReference<Map<String, Object>>() {}));
            row.put("bookingId", publicId);
            return row;
        }).toList();
    }

    @GetMapping("/health")
    public Map<String, String> health() {
        return Map.of("status", "UP");
    }
}
