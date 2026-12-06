package com.booksy.platform.analytics.v2.b;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

class AnalyticsBStatsTest {

    @Test
    void rateIsNullNotZeroWithoutDenominator() {
        Map<String, Object> r = AnalyticsBStats.rate(0, 0);
        assertNull(r.get("v"));
        assertEquals(0L, r.get("n"));
        assertEquals(33.3, AnalyticsBStats.rate(1, 3).get("v"));
        assertEquals(100.0, AnalyticsBStats.rate(5, 3).get("v"));
    }

    @Test
    void percentilesInterpolateAndHandleSmallSamples() {
        assertNull(AnalyticsBStats.percentile(List.of(), 50));
        assertEquals(7.0, AnalyticsBStats.median(List.of(7.0)));
        assertEquals(2.5, AnalyticsBStats.median(List.of(1.0, 2.0, 3.0, 4.0)));
        assertEquals(3.0, AnalyticsBStats.median(List.of(5.0, 1.0, 3.0)));
        // p90 of 1..10 = 9.1 (linear interpolation)
        assertEquals(9.1, AnalyticsBStats.percentile(List.of(1.0, 2.0, 3.0, 4.0, 5.0, 6.0, 7.0, 8.0, 9.0, 10.0), 90));
        assertEquals(10.0, AnalyticsBStats.percentile(List.of(1.0, 10.0), 100));
    }

    @Test
    void agingBucketsUseExclusiveUpperEdges() {
        double[] edges = {6, 24, 48};
        assertEquals(0, AnalyticsBStats.bucketIndex(5.9, edges));
        assertEquals(1, AnalyticsBStats.bucketIndex(6, edges));
        assertEquals(1, AnalyticsBStats.bucketIndex(23.99, edges));
        assertEquals(2, AnalyticsBStats.bucketIndex(24, edges));
        assertEquals(3, AnalyticsBStats.bucketIndex(48, edges));
        List<Map<String, Object>> h = AnalyticsBStats.histogram(List.of(1.0, 7.0, 25.0, 30.0, 100.0), edges, new String[] {"lt6h", "h6_24", "h24_48", "gt48h"});
        assertEquals(List.of(1L, 1L, 2L, 1L), h.stream().map(m -> m.get("count")).toList());
    }

    @Test
    void kFactorIsReferralsPerReferrer() {
        assertNull(AnalyticsBStats.kFactor(5, 0));
        assertEquals(0.0, AnalyticsBStats.kFactor(0, 4));
        assertEquals(1.5, AnalyticsBStats.kFactor(6, 4));
    }

    @Test
    void cacAndPaybackAreNullWithoutCosts() {
        assertNull(AnalyticsBStats.cac(null, 10));
        assertNull(AnalyticsBStats.cac(BigDecimal.ZERO, 10));
        assertNull(AnalyticsBStats.cac(new BigDecimal("500"), 0));
        assertEquals(50.0, AnalyticsBStats.cac(new BigDecimal("500"), 10));
        assertNull(AnalyticsBStats.paybackMonths(null, 20.0));
        assertNull(AnalyticsBStats.paybackMonths(50.0, null));
        assertNull(AnalyticsBStats.paybackMonths(50.0, 0.0));
        assertEquals(2.5, AnalyticsBStats.paybackMonths(50.0, 20.0));
    }

    @Test
    void windowParsesRangesAndWeeks() {
        LocalDate today = LocalDate.of(2026, 12, 6);
        assertEquals(new AnalyticsBWindow(LocalDate.of(2026, 11, 7), today), AnalyticsBWindow.of(null, null, null, today));
        assertEquals(new AnalyticsBWindow(today, today), AnalyticsBWindow.of("1", null, null, today));
        assertEquals(366, AnalyticsBWindow.of("all", null, null, today).days());
        assertEquals(new AnalyticsBWindow(LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 3)),
                AnalyticsBWindow.of("7", LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 3), today));
        assertThrows(IllegalArgumentException.class, () -> AnalyticsBWindow.of("14", null, null, today));
        assertThrows(IllegalArgumentException.class, () -> AnalyticsBWindow.of(null, today, today.minusDays(1), today));
        AnalyticsBWindow w = new AnalyticsBWindow(LocalDate.of(2026, 12, 2), LocalDate.of(2026, 12, 15));
        assertEquals(new AnalyticsBWindow(LocalDate.of(2026, 11, 18), LocalDate.of(2026, 12, 1)), w.previous());
        assertEquals(List.of(LocalDate.of(2026, 11, 30), LocalDate.of(2026, 12, 7), LocalDate.of(2026, 12, 14)), w.buckets("week"));
        assertEquals("day", w.grain(null));
        assertEquals("week", new AnalyticsBWindow(LocalDate.of(2026, 1, 1), today).grain(null));
        assertEquals("day", new AnalyticsBWindow(LocalDate.of(2026, 1, 1), today).grain("day"));
    }
}
