package com.booksy.booking.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.LocalTime;

import org.junit.jupiter.api.Test;

import com.booksy.booking.service.PeakPricing.Rule;

class PeakPricingTest {

    // 2026-11-23 is a Monday (ISO 1).
    private static final Rule FRIDAY_EVENING = new Rule(5, LocalTime.of(18, 0), LocalTime.of(21, 0),
            new BigDecimal("15"));

    @Test
    void coversSlotInsideWindowOnTheRuleWeekday() {
        assertThat(PeakPricing.covers(FRIDAY_EVENING, LocalDateTime.of(2026, 11, 20, 18, 0))).isTrue();
        assertThat(PeakPricing.covers(FRIDAY_EVENING, LocalDateTime.of(2026, 11, 20, 20, 45))).isTrue();
    }

    @Test
    void windowEndIsExclusiveAndStartIsInclusive() {
        assertThat(PeakPricing.covers(FRIDAY_EVENING, LocalDateTime.of(2026, 11, 20, 21, 0))).isFalse();
        assertThat(PeakPricing.covers(FRIDAY_EVENING, LocalDateTime.of(2026, 11, 20, 17, 45))).isFalse();
    }

    @Test
    void otherWeekdayIsNotCovered() {
        assertThat(PeakPricing.covers(FRIDAY_EVENING, LocalDateTime.of(2026, 11, 23, 19, 0))).isFalse();
    }

    @Test
    void surchargeAddsPercentAndRoundsToWholeUnits() {
        assertThat(PeakPricing.surcharge(new BigDecimal("100"), new BigDecimal("10"))).isEqualByComparingTo("110");
        // 179 * 1.15 = 205.85, a salon's whole-unit price is 206
        assertThat(PeakPricing.surcharge(new BigDecimal("179"), new BigDecimal("15"))).isEqualByComparingTo("206");
        assertThat(PeakPricing.surcharge(new BigDecimal("50"), new BigDecimal("30"))).isEqualByComparingTo("65");
    }
}
