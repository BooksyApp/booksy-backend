package com.booksy.staff.api;

import java.time.DayOfWeek;
import java.time.LocalTime;
import java.util.Map;

/**
 * Scheduling view of a staff member. {@code workStart}/{@code workEnd} are keyed by
 * day of week; a day absent from the maps means the staff member does not work that day.
 */
public record StaffInfo(
        long id,
        Long businessId,
        String name,
        Map<DayOfWeek, LocalTime> workStart,
        Map<DayOfWeek, LocalTime> workEnd,
        /** false = hidden specialist: never offered for online booking / public page. */
        boolean visible
) {
    public StaffInfo(long id, Long businessId, String name, Map<DayOfWeek, LocalTime> workStart,
            Map<DayOfWeek, LocalTime> workEnd) {
        this(id, businessId, name, workStart, workEnd, true);
    }

    public boolean worksOn(DayOfWeek day) {
        return workStart != null && workStart.containsKey(day);
    }
}
