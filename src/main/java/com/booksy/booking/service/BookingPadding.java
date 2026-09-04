package com.booksy.booking.service;

import java.time.LocalTime;

/**
 * #150: the availability engine reserves padding_before / padding_after around every
 * booking, but the write-time conflict check only looked at the raw start/end times —
 * so a slot the UI hid for buffer reasons could still be inserted directly, and two
 * zero-gap bookings were accepted even when the service needs a buffer between them.
 *
 * This mirrors {@code AvailabilityCalculationService.addStaffSlots}: each interval is
 * widened by its own service's padding (clamped to the day) and then tested for a
 * plain overlap.
 */
public final class BookingPadding {

    private BookingPadding() {}

    /** True if [aStart,aEnd] widened by its padding overlaps [bStart,bEnd] widened by its padding. */
    public static boolean bufferOverlaps(
            LocalTime aStart, LocalTime aEnd, int aPadBefore, int aPadAfter,
            LocalTime bStart, LocalTime bEnd, int bPadBefore, int bPadAfter) {
        LocalTime aFrom = minusClamped(aStart, aPadBefore);
        LocalTime aTo = plusClamped(aEnd, aPadAfter);
        LocalTime bFrom = minusClamped(bStart, bPadBefore);
        LocalTime bTo = plusClamped(bEnd, bPadAfter);
        return aFrom.isBefore(bTo) && bFrom.isBefore(aTo);
    }

    private static LocalTime minusClamped(LocalTime t, int minutes) {
        if (minutes <= 0) return t;
        long s = t.toSecondOfDay() - minutes * 60L;
        return s <= 0 ? LocalTime.MIN : LocalTime.ofSecondOfDay(s);
    }

    private static LocalTime plusClamped(LocalTime t, int minutes) {
        if (minutes <= 0) return t;
        long s = t.toSecondOfDay() + minutes * 60L;
        return s >= 86_400 ? LocalTime.MAX : LocalTime.ofSecondOfDay(s);
    }
}
