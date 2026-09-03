package com.booksy.timeoff.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import java.time.LocalDate;
import java.time.LocalTime;

/** #147: request-shape validation. Range/conflict rules live in TimeOffService (#191). */
public record CreateTimeOffRequest(
    @Positive(message = "businessId must be positive") Long businessId,
    @NotNull(message = "staffId is required") @Positive Long staffId,
    @NotNull(message = "startDate is required") LocalDate startDate,
    @NotNull(message = "endDate is required") LocalDate endDate,
    LocalTime startTime,
    LocalTime endTime,
    boolean isFullDay,
    @Size(max = 500) String reason,
    boolean isRecurring,
    @Size(max = 50) String recurrencePattern,
    LocalDate recurrenceEndDate
) {}
