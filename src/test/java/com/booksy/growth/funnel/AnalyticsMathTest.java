package com.booksy.growth.funnel;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;

class AnalyticsMathTest {

    @Test
    void pctIsZeroToHundredWithOneDecimal() {
        assertEquals(0.0, AnalyticsMath.pct(5, 0));
        assertEquals(0.0, AnalyticsMath.pct(0, 10));
        assertEquals(33.3, AnalyticsMath.pct(1, 3));
        assertEquals(66.7, AnalyticsMath.pct(2, 3));
        assertEquals(100.0, AnalyticsMath.pct(7, 7));
        assertEquals(100.0, AnalyticsMath.pct(9, 7));
    }

    @Test
    void averageHasTwoDecimalsAndNullWhenEmpty() {
        assertNull(AnalyticsMath.average(0, 0));
        assertEquals(4.33, AnalyticsMath.average(13, 3));
        assertEquals(5.0, AnalyticsMath.average(10, 2));
    }
}
