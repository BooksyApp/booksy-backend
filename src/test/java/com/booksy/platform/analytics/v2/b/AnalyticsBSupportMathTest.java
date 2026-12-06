package com.booksy.platform.analytics.v2.b;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.sql.Timestamp;
import java.util.List;

import org.junit.jupiter.api.Test;

class AnalyticsBSupportMathTest {

    private static final long NOW = Timestamp.valueOf("2026-12-06 12:00:00").getTime();

    private static Timestamp ts(String s) {
        return Timestamp.valueOf(s);
    }

    @Test
    void slaCountsRepliedLateAndUnrepliedAfter24h() {
        List<AnalyticsBSupportService.Tk> rows = List.of(
                new AnalyticsBSupportService.Tk(ts("2026-12-06 09:00:00"), ts("2026-12-06 10:00:00"), null),       // 1 h ok
                new AnalyticsBSupportService.Tk(ts("2026-12-04 09:00:00"), ts("2026-12-05 12:00:00"), null),       // 27 h late
                new AnalyticsBSupportService.Tk(ts("2026-12-05 09:00:00"), null, null),                            // unreplied 27 h
                new AnalyticsBSupportService.Tk(ts("2026-12-06 11:00:00"), null, null));                           // unreplied 1 h: not due
        // {compliant, breaches, openBreaches}
        assertArrayEquals(new long[] {1, 2, 1}, AnalyticsBSupportService.slaCounts(rows, NOW));
    }

    @Test
    void replyAndResolutionTimesSkipOpenTickets() {
        List<AnalyticsBSupportService.Tk> rows = List.of(
                new AnalyticsBSupportService.Tk(ts("2026-12-01 10:00:00"), ts("2026-12-01 10:30:00"), ts("2026-12-02 10:00:00")),
                new AnalyticsBSupportService.Tk(ts("2026-12-02 10:00:00"), ts("2026-12-02 12:00:00"), null),
                new AnalyticsBSupportService.Tk(ts("2026-12-03 10:00:00"), null, null));
        assertEquals(List.of(30.0, 120.0), AnalyticsBSupportService.firstReplyMinutes(rows));
        assertEquals(List.of(24.0), AnalyticsBSupportService.resolutionHours(rows));
        assertEquals(75.0, AnalyticsBStats.median(AnalyticsBSupportService.firstReplyMinutes(rows)));
    }
}
