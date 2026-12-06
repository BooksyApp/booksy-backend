package com.booksy.platform.analytics.v2.b;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.sql.Timestamp;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

class AnalyticsBModerationSlaTest {

    private static final AnalyticsBWindow W = new AnalyticsBWindow(LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 6));
    private static final Timestamp NOW = Timestamp.valueOf("2026-12-06 12:00:00");

    private static Timestamp ts(String s) {
        return Timestamp.valueOf(s);
    }

    @Test
    void emptyListHasNoRateAndNoMedian() {
        Map<String, Object> m = AnalyticsBModerationSlaStub.sla(List.of(), NOW);
        assertNull(((Map<?, ?>) m.get("slaRate")).get("v"));
        assertNull(m.get("medianHours"));
        assertEquals(0, m.get("open"));
    }

    @Test
    void countsOpenBreachesAndResolvedWithin24h() {
        List<AnalyticsBTrustService.Report> rows = List.of(
                new AnalyticsBTrustService.Report(ts("2026-12-06 10:00:00"), null, true),               // open 2 h
                new AnalyticsBTrustService.Report(ts("2026-12-05 08:00:00"), null, true),               // open 28 h: breach
                new AnalyticsBTrustService.Report(ts("2026-12-03 08:00:00"), ts("2026-12-03 20:00:00"), false), // 12 h ok
                new AnalyticsBTrustService.Report(ts("2026-12-02 08:00:00"), ts("2026-12-04 08:00:00"), false)); // 48 h late
        Map<String, Object> m = AnalyticsBModerationSlaStub.sla(rows, NOW);
        assertEquals(2, m.get("open"));
        assertEquals(1L, m.get("breachedOpen"));
        assertEquals(2L, m.get("resolved"));
        assertEquals(1L, m.get("within24h"));
        assertEquals(1L, m.get("lateResolved"));
        // rate = 1 compliant of (2 resolved + 1 open breach)
        assertEquals(33.3, ((Map<?, ?>) m.get("slaRate")).get("v"));
        assertEquals(30.0, m.get("medianHours"));
    }
}

/** Small adapter so the test reads naturally. */
final class AnalyticsBModerationSlaStub {
    static Map<String, Object> sla(List<AnalyticsBTrustService.Report> rows, Timestamp now) {
        return AnalyticsBTrustService.slaOf("content", rows, new AnalyticsBWindow(LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 6)), now.getTime());
    }
}
