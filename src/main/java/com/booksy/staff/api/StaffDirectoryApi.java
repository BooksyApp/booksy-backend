package com.booksy.staff.api;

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
}
