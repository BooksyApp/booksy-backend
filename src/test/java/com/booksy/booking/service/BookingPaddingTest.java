package com.booksy.booking.service;

import org.junit.jupiter.api.Test;

import java.time.LocalTime;

import static org.assertj.core.api.Assertions.assertThat;

/** #150: padded-window overlap detection for the booking-time buffer check. */
class BookingPaddingTest {

    private static LocalTime t(String s) {
        return LocalTime.parse(s);
    }

    @Test
    void backToBackWithNoPaddingDoesNotConflict() {
        assertThat(BookingPadding.bufferOverlaps(
                t("10:00"), t("11:00"), 0, 0,
                t("11:00"), t("12:00"), 0, 0)).isFalse();
    }

    @Test
    void backToBackConflictsWhenTheNewServiceNeedsAnAfterBuffer() {
        // new 10:00–11:00 + 15m after  → occupies to 11:15, clashes with 11:00 start
        assertThat(BookingPadding.bufferOverlaps(
                t("10:00"), t("11:00"), 0, 15,
                t("11:00"), t("12:00"), 0, 0)).isTrue();
    }

    @Test
    void theExistingBookingsBeforeBufferAlsoCounts() {
        // existing 11:00–12:00 with 15m before → occupied from 10:45, clashes with a 10:00–10:50 booking
        assertThat(BookingPadding.bufferOverlaps(
                t("10:00"), t("10:50"), 0, 0,
                t("11:00"), t("12:00"), 15, 0)).isTrue();
    }

    @Test
    void aRealGapLargerThanTheBufferIsFine() {
        assertThat(BookingPadding.bufferOverlaps(
                t("10:00"), t("11:00"), 0, 10,
                t("11:30"), t("12:00"), 10, 0)).isFalse();
    }

    @Test
    void paddingBeforeMidnightClampsInsteadOfWrapping() {
        assertThat(BookingPadding.bufferOverlaps(
                t("00:05"), t("00:30"), 30, 0,
                t("23:30"), t("23:59"), 0, 0)).isFalse();
    }
}
