package com.booksy.staff.api;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

/**
 * Published, in-process surface of the staff module. The only part of
 * {@code com.booksy.staff} another module may import (see {@code ModuleBoundariesTest}).
 */
public interface StaffDirectoryApi {

    /** A single active staff member with their weekly working hours, or empty. */
    Optional<StaffInfo> findStaff(long staffId);

    /** All active staff for a business (empty if none). */
    List<StaffInfo> activeStaff(long businessId);

    /**
     * The shifts written for this exact date (Rota / Shifts screens), ascending. When non-empty they
     * replace the weekly hours for that date (several rows = a split shift); empty means the weekly
     * hours apply. Same rule as the rota view.
     */
    default List<TimeSpan> shiftsOn(long staffId, LocalDate date) {
        return List.of();
    }

    /**
     * Recurring blocks (lunch, a supplier slot...) that make this staff member unavailable on this
     * date: their own and the salon-wide ones (no staff). Only active blocks valid on the date.
     */
    default List<TimeSpan> blocksOn(long staffId, LocalDate date) {
        return List.of();
    }
}
