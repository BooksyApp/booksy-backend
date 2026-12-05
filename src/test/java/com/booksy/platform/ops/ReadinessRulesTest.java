package com.booksy.platform.ops;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;

import org.junit.jupiter.api.Test;

class ReadinessRulesTest {

    @Test
    void fullSalonScoresHundred() {
        Map<String, Object> r = ReadinessRules.evaluate(
                new ReadinessRules.Facts(1, "APPROVED", "ACTIVE", false, true, "hair", 3, 5, 2, 2, 4, false, "Baku", true));
        assertEquals(100, r.get("score"));
        assertTrue((Boolean) r.get("canTakeBookings"));
        assertEquals(0, r.get("blockers"));
    }

    @Test
    void qualityGapsLowerScoreButDoNotBlock() {
        Map<String, Object> r = ReadinessRules.evaluate(
                new ReadinessRules.Facts(1, "APPROVED", "ACTIVE", false, true, "hair", 3, 5, 2, 2, 0, false, null, false));
        assertEquals(75, r.get("score"));
        assertTrue((Boolean) r.get("canTakeBookings"));
    }

    @Test
    void missingServiceAndPendingBlock() {
        Map<String, Object> r = ReadinessRules.evaluate(
                new ReadinessRules.Facts(1, "PENDING", "ACTIVE", false, false, "hair", 0, 5, 1, 0, 1, false, "x", true));
        assertFalse((Boolean) r.get("canTakeBookings"));
        assertEquals(4, r.get("blockers"));
    }
}
