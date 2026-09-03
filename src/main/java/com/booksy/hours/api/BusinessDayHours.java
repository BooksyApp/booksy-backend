package com.booksy.hours.api;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.Set;

/**
 * A business's opening window plus the set of week-days it is open.
 * {@code start}/{@code end} may be null when only {@code openDays} is configured.
 */
public record BusinessDayHours(
        long businessId,
        LocalTime start,
        LocalTime end,
        Set<DayOfWeek> openDays
) {
    public boolean isOpenOn(LocalDate date) {
        return openDays != null && openDays.contains(date.getDayOfWeek());
    }
}
