package com.booksy.booking.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

class CustomerBookingEtaTest {

    @Test
    void travelTimeUsesCityAverageSpeedWithOneMinuteFloor() {
        assertEquals(1, CustomerBookingService.travelMinutes(0.0));
        assertEquals(12, CustomerBookingService.travelMinutes(5.0));
    }

    @Test
    void haversineIsRoughlyRight() {
        // Baku centre to ~1 degree of latitude north is about 111 km.
        double km = CustomerBookingService.haversineKm(40.4, 49.8, 41.4, 49.8);
        assertTrue(km > 110 && km < 112, "was " + km);
    }

    @Test
    void nextSlotsReturnsAscendingDistinctLimitedStarts() {
        AvailabilityCache cache = mock(AvailabilityCache.class);
        var day = mock(com.booksy.booking.dto.DailySlots.class);
        when(day.getAvailableSlots()).thenReturn(List.of("09:00", "10:00", "11:00"));
        when(cache.dailySlots(anyInt(), anyInt(), any(), any())).thenReturn(day);
        SalonClock clock = new SalonClock(mock(JdbcTemplate.class),
                Clock.fixed(Instant.parse("2026-11-20T08:00:00Z"), ZoneOffset.UTC));
        var api = new SlotAvailabilityApiImpl(mock(AvailabilityCalculationService.class), cache, clock);
        List<LocalDateTime> out = api.nextSlots(1L, List.of(5L, 6L), 3, 14);
        assertEquals(List.of(LocalDateTime.of(LocalDate.of(2026, 11, 20), LocalTime.of(9, 0)),
                LocalDateTime.of(2026, 11, 20, 10, 0), LocalDateTime.of(2026, 11, 20, 11, 0)), out);
    }
}
