package com.booksy.booking.service;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

/** Review R-8: "next free" starts from the salon's today, not the UTC server's. */
class NextFreeSalonDayTest {

    @Test
    void lateEveningUtcIsAlreadyTomorrowInBaku() {
        AvailabilityCache cache = mock(AvailabilityCache.class);
        when(cache.dailySlots(anyInt(), anyInt(), any(), any())).thenThrow(new RuntimeException("no slots"));
        // 21:00 UTC on 20 Nov = 01:00 on 21 Nov in Baku (unknown zone -> market default).
        SalonClock clock = new SalonClock(mock(JdbcTemplate.class),
                Clock.fixed(Instant.parse("2026-11-20T21:00:00Z"), ZoneOffset.UTC));
        new SlotAvailabilityApiImpl(mock(AvailabilityCalculationService.class), cache, clock)
                .nextFree(1L, 2L, List.of(3L), 1);
        verify(cache).dailySlots(eq(1), eq(3), eq(LocalDate.of(2026, 11, 21)), eq(2));
    }
}
