package com.booksy.booking.api;

/**
 * Published, in-process surface of the booking module for staff-lifecycle events.
 * The only part of {@code com.booksy.booking} the staff module may import
 * (see {@code ModuleBoundariesTest}).
 */
public interface StaffAppointmentsApi {

    /**
     * Cancel every future (today or later) non-cancelled appointment belonging to a
     * staff member of a business — used when the staff member is deactivated so no
     * bookings are left stranded on an inactive person.
     *
     * @return the number of appointments cancelled
     */
    int cancelFutureAppointmentsForStaff(long businessId, long staffId);
}
