package com.booksy.timeoff.api;

import java.time.LocalDate;
import java.util.List;

/**
 * Published, in-process surface of the time-off module. The only part of
 * {@code com.booksy.timeoff} another module may import (see {@code ModuleBoundariesTest}).
 */
public interface TimeOffApi {

    /** Time-off periods for a staff member overlapping the inclusive [from, to] date range. */
    List<TimeOffPeriod> timeOffFor(long staffId, LocalDate from, LocalDate to);
}
