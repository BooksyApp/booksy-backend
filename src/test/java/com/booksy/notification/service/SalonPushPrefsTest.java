package com.booksy.notification.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalTime;
import java.util.Set;

import org.junit.jupiter.api.Test;

class SalonPushPrefsTest {

    private static SalonPushService.Prefs prefs(Set<String> push, LocalTime qs, LocalTime qe, Set<String> staff) {
        return new SalonPushService.Prefs(push, Set.of(), Set.of(), qs, qe, staff, null);
    }

    @Test
    void everythingIsOnByDefault() {
        SalonPushService.Prefs p = prefs(Set.of(), null, null, Set.of());
        assertTrue(p.pushOn("BOOKING_NEW"));
        assertTrue(p.follows(7L));
        assertFalse(p.quiet(LocalTime.of(3, 0)));
    }

    @Test
    void aSwitchedOffTypeDoesNotPush() {
        SalonPushService.Prefs p = prefs(Set.of("STOCK_LOW"), null, null, Set.of());
        assertFalse(p.pushOn("STOCK_LOW"));
        assertTrue(p.pushOn("BOOKING_NEW"));
    }

    @Test
    void quietHoursWrapMidnight() {
        SalonPushService.Prefs p = prefs(Set.of(), LocalTime.of(22, 0), LocalTime.of(7, 0), Set.of());
        assertTrue(p.quiet(LocalTime.of(23, 30)));
        assertTrue(p.quiet(LocalTime.of(6, 59)));
        assertFalse(p.quiet(LocalTime.of(7, 0)));
        assertFalse(p.quiet(LocalTime.of(12, 0)));
    }

    @Test
    void followedSpecialistsFilterBookings() {
        SalonPushService.Prefs p = prefs(Set.of(), null, null, Set.of("5", "6"));
        assertTrue(p.follows(5L));
        assertFalse(p.follows(9L));
        assertTrue(p.follows(null));
    }

    @Test
    void channelsMapToAndroidChannels() {
        assertEquals("stock", SalonPushService.channelOf("STOCK_LOW"));
        assertEquals("reviews", SalonPushService.channelOf("REVIEW_NEW"));
        assertEquals("bookings", SalonPushService.channelOf("BOOKING_NEW"));
    }
}
