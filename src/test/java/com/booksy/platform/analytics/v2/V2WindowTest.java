package com.booksy.platform.analytics.v2;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDate;

import org.junit.jupiter.api.Test;

class V2WindowTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 6); // Sunday

    private static V2Window parse(String range, String grain, String scope) {
        return V2Window.parse(range, null, null, false, false, grain, scope, 30, TODAY);
    }

    @Test
    void rangesAndAll() {
        assertEquals(LocalDate.of(2026, 11, 7), parse(null, null, null).from());
        assertEquals(LocalDate.of(2026, 12, 6), parse("1", null, null).from());
        assertEquals(366, parse("all", null, null).days());
        assertThrows(IllegalArgumentException.class, () -> parse("14", null, null));
    }

    @Test
    void fromToWinOverRange() {
        V2Window w = V2Window.parse("7", LocalDate.of(2026, 1, 1), LocalDate.of(2026, 1, 10), true, true, null, "all", 30, TODAY);
        assertEquals(10, w.days());
        assertTrue(w.includeTest());
        assertTrue(w.compare());
        assertFalse(w.onlineOnly());
    }

    @Test
    void grainDefaultsToWeekForLongWindows() {
        assertFalse(parse("30", null, null).week());
        assertTrue(parse("90", null, null).week());
        assertTrue(parse("7", "week", null).week());
        assertThrows(IllegalArgumentException.class, () -> parse("7", "month", null));
        assertThrows(IllegalArgumentException.class, () -> parse("7", null, "salon"));
    }

    @Test
    void previousWindowIsEquallyLongAndAdjacent() {
        V2Window w = parse("7", null, null);
        V2Window p = w.previous();
        assertEquals(7, p.days());
        assertEquals(w.from().minusDays(1), p.to());
        assertFalse(p.compare());
    }

    @Test
    void weekBucketsStartOnMondayAndCoverTheWindow() {
        V2Window w = parse("30", "week", null);
        var b = w.buckets();
        assertEquals(java.time.DayOfWeek.MONDAY, b.get(0).getDayOfWeek());
        assertTrue(!b.get(0).isAfter(w.from()));
        assertEquals(LocalDate.of(2026, 11, 30), b.get(b.size() - 1));
        assertEquals(LocalDate.of(2026, 11, 30), w.bucketOf(LocalDate.of(2026, 12, 6)));
    }

    @Test
    void alignedWindowStartsOnAMonday() {
        V2Window w = parse("30", null, null).alignedToWeeks();
        assertEquals(java.time.DayOfWeek.MONDAY, w.from().getDayOfWeek());
        assertTrue(w.week());
    }

    @Test
    void rejectsReversedAndHugeWindows() {
        assertThrows(IllegalArgumentException.class, () -> V2Window.parse(null, TODAY, TODAY.minusDays(1), false, false, null, null, 30, TODAY));
        assertThrows(IllegalArgumentException.class, () -> V2Window.parse(null, TODAY.minusDays(900), TODAY, false, false, null, null, 30, TODAY));
    }
}
