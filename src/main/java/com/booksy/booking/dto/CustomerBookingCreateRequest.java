package com.booksy.booking.dto;

import java.util.List;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

/**
 * #72: typed body for {@code POST /api/customer/bookings}, replacing the raw
 * {@code Map<String,Object>}. #131: businessId / serviceId must be present and &gt; 0.
 * staffId is optional — null or &lt;= 0 means "no preference", and
 * {@link com.booksy.booking.service.CustomerBookingService} auto-assigns a staff
 * member. Date / time strings are parsed in the service via
 * {@link com.booksy.util.TimeParsing} (#140), so a bad value is still a 400.
 *
 * <p>#272: {@code addonIds} — optional extras selected alongside the service. Each
 * one's price is added to the appointment total and its duration extends the booked
 * slot (an addon CRUD API existed but nothing in booking ever consulted it before).
 */
public record CustomerBookingCreateRequest(
        @NotNull(message = "businessId is required") @Positive(message = "businessId must be a positive integer") Long businessId,
        @NotNull(message = "serviceId is required") @Positive(message = "serviceId must be a positive integer") Long serviceId,
        Integer staffId,
        @Size(max = 255) String clientName,
        String appointmentDate,
        String startTime,
        String endTime,
        List<Long> addonIds) {}
