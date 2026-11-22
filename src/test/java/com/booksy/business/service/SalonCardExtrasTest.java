package com.booksy.business.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;

import org.junit.jupiter.api.Test;

class SalonCardExtrasTest {

    private static final ZoneId BAKU = ZoneId.of("Asia/Baku");
    // 2026-11-23 is a Monday.
    private static ZonedDateTime at(String date, String time) {
        return ZonedDateTime.of(LocalDate.parse(date), LocalTime.parse(time), BAKU);
    }

    private static final SalonCardExtras.Window CLOSED = new SalonCardExtras.Window(null, null);

    private static SalonCardExtras.Window w(String a, String b) {
        return new SalonCardExtras.Window(LocalTime.parse(a), LocalTime.parse(b));
    }

    @Test
    void openInsideTheWindowReportsClosingTime() {
        SalonCardExtras.Week week = d -> w("09:00", "21:00");
        var st = SalonCardExtras.state(week, at("2026-11-23", "15:30"));
        assertTrue(st.open());
        assertEquals("21:00", st.closesAt());
        assertNull(st.opensAt());
    }

    @Test
    void beforeOpeningReportsTodaysOpening() {
        SalonCardExtras.Week week = d -> w("09:00", "21:00");
        var st = SalonCardExtras.state(week, at("2026-11-23", "07:15"));
        assertFalse(st.open());
        assertEquals("09:00", st.opensAt());
        assertNull(st.opensOn());
        assertEquals("2026-11-23T09:00", st.nextOpenAt());
    }

    @Test
    void afterClosingReportsTomorrow() {
        SalonCardExtras.Week week = d -> w("09:00", "21:00");
        var st = SalonCardExtras.state(week, at("2026-11-23", "22:00"));
        assertFalse(st.open());
        assertEquals("09:00", st.opensAt());
        assertEquals("2026-11-24", st.opensOn());
    }

    @Test
    void closureDayIsClosedAndSkipsToNextOpenDay() {
        // Monday and Tuesday closed (holiday), Wednesday open 10:00-18:00.
        SalonCardExtras.Week week = d -> d.isBefore(LocalDate.parse("2026-11-25")) ? CLOSED : w("10:00", "18:00");
        var st = SalonCardExtras.state(week, at("2026-11-23", "12:00"));
        assertFalse(st.open());
        assertEquals("10:00", st.opensAt());
        assertEquals("2026-11-25", st.opensOn());
    }

    @Test
    void overnightShiftCoversBothSidesOfMidnight() {
        SalonCardExtras.Week week = d -> w("18:00", "02:00");
        assertTrue(SalonCardExtras.state(week, at("2026-11-23", "23:00")).open());
        var small = SalonCardExtras.state(week, at("2026-11-24", "01:00"));
        assertTrue(small.open());
        assertEquals("02:00", small.closesAt());
        assertFalse(SalonCardExtras.state(week, at("2026-11-23", "12:00")).open());
    }

    @Test
    void yesterdaysNightShiftKeepsATodayClosedSalonOpenInTheSmallHours() {
        SalonCardExtras.Week week = d -> d.equals(LocalDate.parse("2026-11-23")) ? w("18:00", "02:00") : CLOSED;
        var st = SalonCardExtras.state(week, at("2026-11-24", "01:00"));
        assertTrue(st.open());
        assertEquals("02:00", st.closesAt());
    }

    @Test
    void neverOpenReportsNothing() {
        var st = SalonCardExtras.state(d -> CLOSED, at("2026-11-23", "12:00"));
        assertFalse(st.open());
        assertNull(st.opensAt());
        assertNull(st.nextOpenAt());
    }
}
