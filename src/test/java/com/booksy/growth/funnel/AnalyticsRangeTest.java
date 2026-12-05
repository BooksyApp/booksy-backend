package com.booksy.growth.funnel;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.LocalDate;

import org.junit.jupiter.api.Test;

class AnalyticsRangeTest {

    @Test
    void rangeEndsAtToAndPreviousIsEquallyLong() {
        var r = AnalyticsRange.of(7, null, LocalDate.parse("2026-12-06"));
        assertEquals(LocalDate.parse("2026-11-30"), r.from());
        assertEquals(7, r.days());
        var p = r.previous();
        assertEquals(LocalDate.parse("2026-11-23"), p.from());
        assertEquals(LocalDate.parse("2026-11-29"), p.to());
        assertEquals(1, AnalyticsRange.of(1, null, LocalDate.parse("2026-12-06")).days());
    }

    @Test
    void badRangeRejected() {
        assertThrows(IllegalArgumentException.class, () -> AnalyticsRange.of(5, null, null));
        assertThrows(IllegalArgumentException.class, () -> AnalyticsRange.of(null, LocalDate.parse("2026-12-06"), LocalDate.parse("2026-12-01")));
    }
}
