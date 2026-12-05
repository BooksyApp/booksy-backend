package com.booksy.growth.funnel;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.booksy.growth.funnel.AnalyticsSummaryService.Step;

class AnalyticsSummaryStuckAtTest {

    @Test
    void picksStepWithMostLostWhenAtLeast60PercentLeft() {
        Map<String, Object> r = AnalyticsSummaryService.stuckAt(List.of(new Step("a", "A", 100), new Step("b", "B", 30), new Step("c", "C", 5)));
        assertEquals("a", r.get("key"));
        assertEquals(100L, r.get("reached"));
        assertEquals(70.0, r.get("leftPct"));
    }

    @Test
    void nullWhenFewerThan20Reached() {
        assertNull(AnalyticsSummaryService.stuckAt(List.of(new Step("a", "A", 19), new Step("b", "B", 0))));
    }

    @Test
    void nullWhenLessThan60PercentLeft() {
        assertNull(AnalyticsSummaryService.stuckAt(List.of(new Step("a", "A", 100), new Step("b", "B", 41), new Step("c", "C", 40))));
    }

    @Test
    void exactly60PercentCounts() {
        assertEquals("a", AnalyticsSummaryService.stuckAt(List.of(new Step("a", "A", 50), new Step("b", "B", 20))).get("key"));
    }
}
