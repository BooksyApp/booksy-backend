package com.booksy.platform.analytics.v2;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

class ExecutiveHeadlineTest {

    @Test
    void zeroBookingsSaysNoneNotZeroPercent() {
        List<String> l = ExecutiveHeadline.build(1, 20, 1, 0, 0, 0, 2, 0, 0, 0, 7);
        assertTrue(l.get(0).contains("1 / 20"));
        assertTrue(l.get(1).contains("onlayn rezerv yoxdur"));
        assertTrue(l.size() == 3);
    }

    @Test
    void smallDataIsFlagged() {
        List<String> l = ExecutiveHeadline.build(3, 20, 2, 1, 4, 5, 3, 2, 1, 2, 7);
        assertTrue(l.get(0).contains("rezerv edilə bilən: 2"));
        assertTrue(l.get(1).contains("10-dan az"));
        assertTrue(l.stream().anyMatch(x -> x.contains("Təsdiq gözləyən salon: 1")));
        assertTrue(l.stream().anyMatch(x -> x.contains("Açıq iş")));
    }
}
