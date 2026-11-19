package com.booksy.staff.rent;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.booksy.staff.rent.ChairRentService.Rental;

class ChairRentServiceTest {

    @Test
    void monthlyDueDatesRunFromTheStartMonthToTheNextDueAfterToday() {
        Rental r = new Rental("MONTHLY", new BigDecimal("500"), 5, LocalDate.of(2026, 1, 15), true);
        List<LocalDate> due = ChairRentService.dueDates(r, LocalDate.of(2026, 11, 19));
        // The first due date on or after the start is Feb 5 (Jan 5 is before the start).
        assertThat(due.get(0)).isEqualTo(LocalDate.of(2026, 2, 5));
        assertThat(due.get(due.size() - 1)).isEqualTo(LocalDate.of(2026, 12, 5));
    }

    @Test
    void weeklyDueDatesFollowTheIsoWeekday() {
        // 2026-11-02 is a Monday; due day 1 = Monday.
        Rental r = new Rental("WEEKLY", new BigDecimal("80"), 1, LocalDate.of(2026, 11, 2), true);
        List<LocalDate> due = ChairRentService.dueDates(r, LocalDate.of(2026, 11, 19));
        assertThat(due).containsExactly(LocalDate.of(2026, 11, 2), LocalDate.of(2026, 11, 9),
                LocalDate.of(2026, 11, 16), LocalDate.of(2026, 11, 23));
    }

    @Test
    void weeklyDueDayAfterTheStartDayStartsTheSameWeek() {
        // Start Monday 2026-11-02, due day 3 = Wednesday: first due is Wed 2026-11-04.
        Rental r = new Rental("WEEKLY", new BigDecimal("80"), 3, LocalDate.of(2026, 11, 2), true);
        assertThat(ChairRentService.dueDates(r, LocalDate.of(2026, 11, 2)).get(0))
                .isEqualTo(LocalDate.of(2026, 11, 4));
    }

    @Test
    void dueDatesAreCappedToTheNewestRows() {
        Rental r = new Rental("WEEKLY", new BigDecimal("80"), 1, LocalDate.of(2020, 1, 6), true);
        List<LocalDate> due = ChairRentService.dueDates(r, LocalDate.of(2026, 11, 19));
        assertThat(due).hasSize(ChairRentService.MAX_ROWS);
        assertThat(due.get(due.size() - 1)).isAfter(LocalDate.of(2026, 11, 18));
    }
}
