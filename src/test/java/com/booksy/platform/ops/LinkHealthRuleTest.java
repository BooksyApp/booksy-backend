package com.booksy.platform.ops;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;

import org.junit.jupiter.api.Test;

class LinkHealthRuleTest {

    private static final Set<Integer> OK2XX = Set.of(200);

    @Test
    void throttleAndTimeoutAreUnchecked() {
        assertEquals("UNCHECKED", LinkHealthRule.classify(429, OK2XX, false));
        assertEquals("UNCHECKED", LinkHealthRule.classify(503, OK2XX, false));
        assertEquals("UNCHECKED", LinkHealthRule.classify(null, OK2XX, false));
        assertEquals("FAIL", LinkHealthRule.classify(404, OK2XX, false));
        assertEquals("FAIL", LinkHealthRule.classify(500, OK2XX, false));
        assertEquals("OK", LinkHealthRule.classify(200, OK2XX, false));
        assertEquals("NOT_PUBLIC", LinkHealthRule.classify(404, OK2XX, true));
    }

    @Test
    void uncheckedNeverBecomesFailAndKeepsCounter() {
        var s = LinkHealthRule.apply(null, "OK", 200).next();
        for (int i = 0; i < 5; i++) {
            var o = LinkHealthRule.apply(s, "UNCHECKED", 429);
            assertEquals("UNCHECKED", o.displayStatus());
            assertEquals("Yoxlanmadı: sayt cavab vermədi (429)", o.note());
            s = o.next();
        }
        assertEquals("OK", s.lastGoodStatus());
        assertEquals(0, s.consecutiveFails());
    }

    @Test
    void failOnlyAfterTwoConsecutive() {
        var s = LinkHealthRule.apply(null, "OK", 200).next();
        var first = LinkHealthRule.apply(s, "FAIL", 404);
        assertEquals("OK", first.displayStatus());
        assertTrue(first.note().startsWith("Yoxlanmadı"));
        var second = LinkHealthRule.apply(first.next(), "FAIL", 404);
        assertEquals("FAIL", second.displayStatus());
    }

    @Test
    void okResetsCounter() {
        var s = LinkHealthRule.apply(null, "OK", 200).next();
        s = LinkHealthRule.apply(s, "FAIL", 404).next();
        s = LinkHealthRule.apply(s, "OK", 200).next();
        assertEquals("OK", LinkHealthRule.apply(s, "FAIL", 404).displayStatus());
    }

    @Test
    void firstEverFailureWithoutHistoryIsUnchecked() {
        assertEquals("UNCHECKED", LinkHealthRule.apply(null, "FAIL", 404).displayStatus());
    }
}
