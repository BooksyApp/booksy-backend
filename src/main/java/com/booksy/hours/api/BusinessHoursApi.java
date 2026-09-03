package com.booksy.hours.api;

import java.time.LocalDate;

/**
 * Published, in-process surface of the business-hours module. The only part of
 * {@code com.booksy.hours} another module may import (see {@code ModuleBoundariesTest}).
 */
public interface BusinessHoursApi {

    /**
     * Opening hours for a business on a given date. Never null — falls back to a
     * default (Mon–Fri 09:00–17:00) when the business has configured none.
     */
    BusinessDayHours hoursForDate(long businessId, LocalDate date);
}
