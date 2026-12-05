package com.booksy.growth.pipeline;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

class PipelineFitTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 5);
    private static final Instant NOW = Instant.parse("2026-12-05T08:00:00Z");

    @Test
    void scoreAndReason() {
        PipelineFit.Fit f = PipelineFit.fit(new PipelineFit.Input("A", 22200, "bəli (son 30 gün)", "+994 50 111 22 33", "7+ usta", LocalDate.of(2026, 12, 2)), TODAY);
        assertEquals(95, f.score());
    }

    @Test
    void scoreSum() {
        PipelineFit.Fit f = PipelineFit.fit(new PipelineFit.Input("B", 3000, "bəli (son 30 gün)", "+994 50 111 22 33", null, null), TODAY);
        assertEquals(25 + 15 + 15 + 10, f.score());
        assertEquals("Orta prioritet, 2 000+ izləyici", f.reason());
    }

    @Test
    void inactivePenaltyAndClamp() {
        assertEquals(0, PipelineFit.fit(new PipelineFit.Input(null, null, "yox (90+ gün)", null, null, null), TODAY).score());
        assertEquals("Məlumat azdır", PipelineFit.fit(new PipelineFit.Input(null, null, null, null, null, null), TODAY).reason());
    }

    @Test
    void teamSignal() {
        assertTrue(PipelineFit.multiTeam("bio-da 7+ usta adı"));
        assertTrue(PipelineFit.multiTeam("2GIS: 2 filial; 782 post"));
        assertTrue(!PipelineFit.multiTeam("tək usta/kiçik studiya"));
        assertTrue(!PipelineFit.multiTeam("2GIS: 1 filial; 386 post"));
    }

    @Test
    void nextBest() {
        assertEquals("Cavab yaz", PipelineFit.nextBest("REPLIED", null, null, NOW, "x", NOW).get("label"));
        var t = PipelineFit.nextBest("WRITTEN", "Təqib yaz", null, NOW.minusSeconds(4 * 86400), "x", NOW);
        assertEquals("4 gün keçib, cavab yoxdur", t.get("reason"));
        assertEquals("Zəng", PipelineFit.nextBest("WRITTEN", "Zəng", NOW.minusSeconds(60), NOW.minusSeconds(86400), "x", NOW).get("label"));
        assertEquals("fit", PipelineFit.nextBest("TARGET", null, null, null, "fit", NOW).get("reason"));
        assertEquals("Quraşdırmağa başla", PipelineFit.nextBest("AGREED", null, null, null, "x", NOW).get("label"));
        assertNull(PipelineFit.nextBest("LIVE", "x", NOW.minusSeconds(60), null, "x", NOW));
        assertNull(PipelineFit.nextBest("WRITTEN", null, null, NOW.minusSeconds(86400), "x", NOW));
    }

    @Test
    void queueOrder() {
        Instant old = NOW.minusSeconds(5 * 86400);
        assertEquals(-1, PipelineFit.queueGroup("TARGET", NOW.plusSeconds(60), null, NOW));   // snoozed
        assertEquals(-1, PipelineFit.queueGroup("REPLIED", null, null, NOW));
        assertEquals(-1, PipelineFit.queueGroup("WRITTEN", null, NOW.minusSeconds(86400), NOW));
        assertEquals(0, PipelineFit.queueGroup("WRITTEN", NOW.minusSeconds(10), old, NOW));
        assertEquals(1, PipelineFit.queueGroup("TARGET", null, null, NOW));
        assertEquals(2, PipelineFit.queueGroup("WRITTEN", null, old, NOW));
        List<PipelineFit.QueueKey> l = new ArrayList<>(List.of(
                new PipelineFit.QueueKey(2, null, 0, 1, old),
                new PipelineFit.QueueKey(1, null, 50, 5, null),
                new PipelineFit.QueueKey(1, null, 80, 9, null),
                new PipelineFit.QueueKey(1, null, 80, 2, null),
                new PipelineFit.QueueKey(0, NOW, 0, 3, old)));
        l.sort(PipelineFit.QUEUE_ORDER);
        assertEquals(0, l.get(0).group());
        assertEquals(2, l.get(1).rank());
        assertEquals(9, l.get(2).rank());
        assertEquals(50, l.get(3).fit());
        assertEquals(2, l.get(4).group());
    }

    @Test
    void quietHoursAndFollowUp() {
        assertTrue(PipelineFit.quietHours(ZonedDateTime.parse("2026-12-05T22:30:00+04:00[Asia/Baku]")));
        assertTrue(PipelineFit.quietHours(ZonedDateTime.parse("2026-12-05T07:59:00+04:00[Asia/Baku]")));
        assertTrue(!PipelineFit.quietHours(ZonedDateTime.parse("2026-12-05T22:29:00+04:00[Asia/Baku]")));
        assertTrue(!PipelineFit.quietHours(ZonedDateTime.parse("2026-12-05T08:00:00+04:00[Asia/Baku]")));
        assertEquals(Instant.parse("2026-12-08T06:00:00Z"), PipelineFit.followUpAt(NOW, 3));
    }

    @Test
    void importHelpers() {
        String link = PipelineFit.APP_STORE_LINK;
        assertEquals("a " + link + ". b", PipelineFit.cleanAppStoreLinks("a https://apps.apple.com/us/app/booqi/id1. b"));
        assertEquals("no link", PipelineFit.cleanAppStoreLinks("no link"));
        assertEquals(LocalDate.of(2026, 12, 2), PipelineFit.parseDate("2026-12-02"));
        assertEquals(LocalDate.of(2026, 12, 2), PipelineFit.parseDate("02.12.2026"));
        assertNull(PipelineFit.parseDate(""));
        assertNull(PipelineFit.parseDate("yoxlanmalı"));
        assertEquals("Bir cavab çox az məlumatdır", PipelineFit.weekNote(1));
        assertNull(PipelineFit.weekNote(3));
    }
}
