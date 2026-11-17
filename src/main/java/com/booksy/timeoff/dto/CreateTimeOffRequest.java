package com.booksy.timeoff.dto;

import java.time.LocalDate;
import java.time.LocalTime;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

/**
 * #147: request-shape validation. Range/conflict rules live in TimeOffService (#191).
 * #255: {@code isFullDay}/{@code isRecurring} are boxed so a partial update (PUT) can
 * omit them and leave the stored value unchanged; create() defaults them to true / false.
 */
public record CreateTimeOffRequest(
    @Positive(message = "businessId must be positive") @com.booksy.platform.ids.api.IdOf(com.booksy.platform.ids.api.PublicIdKind.BUSINESS) Long businessId,
    @NotNull(message = "staffId is required") @Positive @com.booksy.platform.ids.api.IdOf(com.booksy.platform.ids.api.PublicIdKind.STAFF) Long staffId,
    @NotNull(message = "startDate is required") LocalDate startDate,
    @NotNull(message = "endDate is required") LocalDate endDate,
    LocalTime startTime,
    LocalTime endTime,
    Boolean isFullDay,
    @Size(max = 500) String reason,
    Boolean isRecurring,
    @Size(max = 50) String recurrencePattern,
    LocalDate recurrenceEndDate,
    /**
     * #48: the manager app has always shown an "Approved" checkbox with the caption
     * "(Requires manager approval)" when unchecked, but the record had no field for it,
     * so Spring dropped the value and create() approved everything unconditionally. The
     * workflow the UI promised did not exist.
     *
     * Null keeps the old behaviour (approved) for any caller that does not send it.
     */
    Boolean isApproved
) {}
