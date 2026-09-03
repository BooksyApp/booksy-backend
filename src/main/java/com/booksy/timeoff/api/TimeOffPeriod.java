package com.booksy.timeoff.api;

import java.time.LocalDate;
import java.time.LocalTime;

/**
 * A block of staff time-off. {@code fullDay} (or both times null) blocks the whole day;
 * otherwise {@code start}/{@code end} bound the unavailable window on each date in range.
 */
public record TimeOffPeriod(
        long staffId,
        LocalDate startDate,
        LocalDate endDate,
        LocalTime start,
        LocalTime end,
        boolean fullDay
) {
    public boolean blocksDate(LocalDate date) {
        if (date.isBefore(startDate) || date.isAfter(endDate)) return false;
        return fullDay || (start == null && end == null);
    }

    public boolean blocksSlot(LocalDate date, LocalTime slotStart, LocalTime slotEnd) {
        if (date.isBefore(startDate) || date.isAfter(endDate)) return false;
        if (fullDay || (start == null && end == null)) return true;
        LocalTime offStart = start != null ? start : LocalTime.MIN;
        LocalTime offEnd = end != null ? end : LocalTime.MAX;
        return slotStart.isBefore(offEnd) && slotEnd.isAfter(offStart);
    }
}
