package com.booksy.booking.dto;

import java.util.Map;

/**
 * One reason a salon-side booking could not be saved as asked. {@code type} is machine
 * readable (the hub renders its own localized sentence from it plus {@code params});
 * {@code detail} is the same fact in plain English for logs and other clients.
 *
 * Types: CLOSED_DAY, OUTSIDE_HOURS, STAFF_NOT_WORKING, STAFF_OUTSIDE_SHIFT, STAFF_TIME_OFF,
 * DOUBLE_BOOKING, BUFFER_CONFLICT, MIN_LEAD_TIME, MAX_ADVANCE, STAFF_NOT_ASSIGNED.
 */
public record BookingConflict(String type, String detail, Map<String, Object> params) {

    public static BookingConflict of(String type, String detail) {
        return new BookingConflict(type, detail, Map.of());
    }

    public static BookingConflict of(String type, String detail, Map<String, Object> params) {
        return new BookingConflict(type, detail, params);
    }
}
