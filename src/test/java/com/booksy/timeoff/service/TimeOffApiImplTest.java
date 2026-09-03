package com.booksy.timeoff.service;

import com.booksy.timeoff.api.TimeOffPeriod;
import com.booksy.timeoff.model.TimeOff;
import com.booksy.timeoff.repository.TimeOffRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** #49: recurring time-off is expanded into concrete occurrences within the query window. */
class TimeOffApiImplTest {

    private TimeOffService service;
    private TimeOffRepository repo;
    private TimeOffApiImpl api;

    private final LocalDate mon1 = firstMondayOfNextMonth();

    private static LocalDate firstMondayOfNextMonth() {
        LocalDate d = LocalDate.now().plusMonths(1).withDayOfMonth(1);
        while (d.getDayOfWeek() != DayOfWeek.MONDAY) d = d.plusDays(1);
        return d;
    }

    @BeforeEach
    void setUp() {
        service = mock(TimeOffService.class);
        repo = mock(TimeOffRepository.class);
        api = new TimeOffApiImpl(service, repo);
        when(service.getByStaffAndDateRange(anyLong(), any(), any())).thenReturn(List.of());
    }

    private TimeOff weeklyMondayOff(LocalDate firstMonday, LocalDate recurrenceEnd) {
        TimeOff t = new TimeOff();
        t.setStaffId(7L);
        t.setStartDate(firstMonday);
        t.setEndDate(firstMonday);          // single-day block
        t.setFullDay(true);
        t.setRecurring(true);
        t.setRecurrencePattern("WEEKLY");
        t.setRecurrenceEndDate(recurrenceEnd);
        return t;
    }

    @Test
    @DisplayName("a weekly Monday-off blocks every Monday in a 4-week window, not just the first")
    void weeklyExpandsAcrossWindow() {
        when(repo.findByStaffIdAndIsRecurringTrue(7L))
                .thenReturn(List.of(weeklyMondayOff(mon1, mon1.plusYears(1))));

        List<TimeOffPeriod> periods = api.timeOffFor(7L, mon1, mon1.plusWeeks(3));

        assertThat(periods).hasSize(4);
        assertThat(periods).allMatch(p -> p.startDate().getDayOfWeek() == DayOfWeek.MONDAY && p.fullDay());
        assertThat(periods).extracting(TimeOffPeriod::startDate)
                .containsExactlyInAnyOrder(mon1, mon1.plusWeeks(1), mon1.plusWeeks(2), mon1.plusWeeks(3));
    }

    @Test
    @DisplayName("recurrenceEndDate caps the expansion")
    void recurrenceEndCaps() {
        when(repo.findByStaffIdAndIsRecurringTrue(7L))
                .thenReturn(List.of(weeklyMondayOff(mon1, mon1.plusWeeks(1))));   // ends after 2 occurrences

        List<TimeOffPeriod> periods = api.timeOffFor(7L, mon1, mon1.plusWeeks(8));

        assertThat(periods).extracting(TimeOffPeriod::startDate)
                .containsExactlyInAnyOrder(mon1, mon1.plusWeeks(1));
    }

    @Test
    @DisplayName("blocksDate() on an expanded occurrence works for a later week")
    void expandedOccurrenceBlocksLaterWeek() {
        when(repo.findByStaffIdAndIsRecurringTrue(7L))
                .thenReturn(List.of(weeklyMondayOff(mon1, null)));

        LocalDate week3Monday = mon1.plusWeeks(3);
        List<TimeOffPeriod> periods = api.timeOffFor(7L, week3Monday, week3Monday);

        assertThat(periods).anyMatch(p -> p.blocksDate(week3Monday));
    }
}
