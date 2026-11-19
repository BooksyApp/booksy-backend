package com.booksy.booking.api;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.UUID;

/**
 * FG-W5-11: what the open API may ask of the booking module. A booking made here follows the same
 * rules as one a salon makes in the hub (working hours, time off, buffers, double booking), without
 * the salon's "book anyway" override: an integration cannot force a booking through.
 */
public interface ExternalBookingApi {

    /**
     * @param businessId  the salon of the API key (never taken from the request)
     * @param serviceId   internal id, already checked to belong to {@code businessId}
     * @param staffId     internal id, already checked to belong to {@code businessId}
     * @param idempotencyKey unique per key and caller-chosen value, or null
     */
    record NewBooking(long businessId, long serviceId, long staffId, LocalDate date, LocalTime startTime,
                      String clientName, String clientPhone, String clientEmail, String notes,
                      String idempotencyKey) {}

    /** The new booking's public id. Throws a 4xx ResponseStatusException when it cannot be booked. */
    UUID create(NewBooking booking);
}
