package com.booksy.booking.dto;

/**
 * #72: typed body for {@code PUT /api/customer/bookings/{id}} (reschedule),
 * replacing the raw {@code Map<String,Object>}. All three fields are optional — an
 * absent field keeps the appointment's current value; #189: if {@code startTime}
 * moves but {@code endTime} is absent, the service shifts the end by the same delta.
 * Values are parsed in {@link com.booksy.booking.service.CustomerBookingService}
 * via {@link com.booksy.util.TimeParsing}.
 */
public record CustomerBookingRescheduleRequest(
        String appointmentDate,
        String startTime,
        String endTime) {}
