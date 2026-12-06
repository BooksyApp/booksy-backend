package com.booksy.platform.analytics.v2;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

class V2MathTest {

    @Test
    void percentIsNullNotZeroWithoutDenominator() {
        assertNull(V2Math.pct(0, 0));
        assertNull(V2Math.pct(3, 0));
        assertEquals(0.0, V2Math.pct(0, 5));
        assertEquals(33.3, V2Math.pct(1, 3));
        assertEquals(100.0, V2Math.pct(7, 5));
    }

    @Test
    void rateCarriesNumeratorAndDenominatorForSmallDataRules() {
        Map<String, Object> r = V2Math.rate(2, 8);
        assertEquals(25.0, r.get("v"));
        assertEquals(2L, r.get("num"));
        assertEquals(8L, r.get("n"));
        assertNull(V2Math.rate(0, 0).get("v"));
    }

    @Test
    void medianAndPercentileInterpolate() {
        assertNull(V2Math.median(List.of()));
        assertEquals(5.0, V2Math.median(List.of(5.0)));
        assertEquals(2.5, V2Math.median(List.of(4.0, 1.0, 3.0, 2.0)));
        assertEquals(3.7, V2Math.percentile(List.of(1.0, 2.0, 3.0, 4.0, 5.0), 0.675), 1e-9);
        assertEquals(9.1, V2Math.percentile(List.of(1.0, 10.0), 0.9), 1e-9);
    }

    @Test
    void bucketsAreOpenEnded() {
        double[] b = {10, 20, 30};
        assertEquals(0, V2Math.bucketIndex(9.99, b));
        assertEquals(1, V2Math.bucketIndex(10, b));
        assertEquals(3, V2Math.bucketIndex(500, b));
    }

    @Test
    void histogramPercentagesAreNullOnEmpty() {
        var h = V2Math.histogram(new String[] {"a", "b"}, new String[] {"A", "B"}, new long[] {0, 0});
        assertNull(h.get(0).get("pct"));
        var h2 = V2Math.histogram(new String[] {"a", "b"}, new String[] {"A", "B"}, new long[] {1, 3});
        assertEquals(25.0, h2.get(0).get("pct"));
    }

    @Test
    void utilisationFillAndEmptyMinutes() {
        assertNull(V2Math.fillPct(30, 0));
        assertEquals(50.0, V2Math.fillPct(240, 480));
        assertEquals(100.0, V2Math.fillPct(600, 480));
        assertEquals(240L, V2Math.emptyMinutes(240, 480));
        assertEquals(0L, V2Math.emptyMinutes(600, 480));
    }

    @Test
    void deltaIsNullWhenPreviousIsZero() {
        assertNull(V2Math.deltaPct(5.0, 0.0));
        assertNull(V2Math.deltaPct(null, 3.0));
        assertEquals(50.0, V2Math.deltaPct(15.0, 10.0));
        assertEquals(-25.0, V2Math.deltaPct(15.0, 20.0));
    }

    @Test
    void cohortWeekMaturity() {
        LocalDate cohort = LocalDate.of(2026, 11, 2); // Monday
        // week 1 = 9..15 Nov: mature from 15 Nov on
        assertFalse(V2Math.weekMature(cohort, 1, LocalDate.of(2026, 11, 14)));
        assertTrue(V2Math.weekMature(cohort, 1, LocalDate.of(2026, 11, 15)));
        assertFalse(V2Math.weekMature(cohort, 4, LocalDate.of(2026, 12, 5)));
    }

    @Test
    void cohortCellsHideSmallCohortsAndImmatureWeeks() {
        Map<String, Object> tiny = V2Math.cohortCell(1, 4, true);
        assertNull(tiny.get("v"));
        assertEquals(true, tiny.get("hidden"));
        Map<String, Object> young = V2Math.cohortCell(0, 30, false);
        assertNull(young.get("v"));
        assertNull(young.get("num"));
        Map<String, Object> ok = V2Math.cohortCell(6, 24, true);
        assertEquals(25.0, ok.get("v"));
        assertEquals(false, ok.get("hidden"));
    }

    @Test
    void wilsonIntervalContainsTheEstimate() {
        double[] w = V2Math.wilson(8, 20);
        assertTrue(w[0] < 40.0 && 40.0 < w[1]);
        assertNull(V2Math.wilson(0, 0));
    }
}
