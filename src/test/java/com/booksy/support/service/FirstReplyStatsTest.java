package com.booksy.support.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.booksy.support.service.FirstReplyStats.Ticket;

class FirstReplyStatsTest {

    private static final Instant NOW = Instant.parse("2026-12-06T12:00:00Z");

    private static Ticket t(String created, String reply) {
        return new Ticket(Instant.parse(created), reply == null ? null : Instant.parse(reply));
    }

    @Test
    void emptyHasNoAverageOrMedian() {
        var r = FirstReplyStats.of(List.of(), NOW);
        assertNull(r.averageMinutes());
        assertNull(r.medianMinutes());
        assertEquals(0, r.breached());
    }

    @Test
    void medianOfOddAndEvenAndAverage() {
        var odd = FirstReplyStats.of(List.of(
                t("2026-12-05T10:00:00Z", "2026-12-05T10:10:00Z"),
                t("2026-12-05T10:00:00Z", "2026-12-05T10:30:00Z"),
                t("2026-12-05T10:00:00Z", "2026-12-05T11:00:00Z")), NOW);
        assertEquals(30.0, odd.medianMinutes());
        assertEquals(33.3, odd.averageMinutes());
        var even = FirstReplyStats.of(List.of(
                t("2026-12-05T10:00:00Z", "2026-12-05T10:10:00Z"),
                t("2026-12-05T10:00:00Z", "2026-12-05T10:30:00Z")), NOW);
        assertEquals(20.0, even.medianMinutes());
    }

    @Test
    void slowReplyAndOldUnansweredBreachSla_freshUnansweredDoesNot() {
        var r = FirstReplyStats.of(List.of(
                t("2026-12-01T10:00:00Z", "2026-12-02T11:00:00Z"),   // 25 h: breach
                t("2026-12-01T10:00:00Z", "2026-12-02T10:00:00Z"),   // exactly 24 h: ok
                t("2026-12-04T10:00:00Z", null),                      // unanswered, 50 h old: breach
                t("2026-12-06T10:00:00Z", null)), NOW);               // unanswered, 2 h old: not yet
        assertEquals(2, r.breached());
        assertEquals(2, r.answered());
        assertEquals(4, r.total());
    }

    @Test
    void replyBeforeCreationIsClampedToZero() {
        var r = FirstReplyStats.of(List.of(t("2026-12-05T10:00:00Z", "2026-12-05T09:59:00Z")), NOW);
        assertEquals(0.0, r.medianMinutes());
    }
}
