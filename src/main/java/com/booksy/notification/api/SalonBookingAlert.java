package com.booksy.notification.api;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalTime;

/**
 * Tells the salon (owner, and the booked staff member) that a customer booked, cancelled or
 * moved a booking themselves (LR-01). Sent only for the customer's own actions — a booking the
 * salon made or changed in the hub needs no email to the salon.
 *
 * @param kind NEW, CANCELLED or RESCHEDULED
 */
public record SalonBookingAlert(
        long bookingId,
        long businessId,
        String kind,
        String clientName,
        String serviceName,
        Long staffId,
        LocalDate date,
        LocalTime start,
        LocalTime end,
        BigDecimal price,
        String cancelReason) {

    public static final String NEW = "NEW";
    public static final String CANCELLED = "CANCELLED";
    public static final String RESCHEDULED = "RESCHEDULED";
    /** The customer is running late; {@code cancelReason} carries the minutes. */
    public static final String LATE = "LATE";
    /** A new online booking that waits for the salon's own confirmation (manual confirmation mode). */
    public static final String PENDING = "PENDING";
}
