package com.booksy.booking.service;

import com.booksy.hours.api.BusinessDayHours;
import com.booksy.hours.api.BusinessHoursApi;
import com.booksy.staff.api.StaffDirectoryApi;
import com.booksy.staff.api.StaffInfo;
import com.booksy.timeoff.api.TimeOffApi;
import com.booksy.timeoff.api.TimeOffPeriod;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** #47: booking create/update must reject slots outside business/staff hours or on time-off. */
class BookingScheduleValidatorTest {

    private BusinessHoursApi hours;
    private StaffDirectoryApi staff;
    private TimeOffApi timeOff;
    private BookingScheduleValidator validator;

    private final LocalDate monday = nextMonday();

    private static LocalDate nextMonday() {
        LocalDate d = LocalDate.now().plusDays(1);
        while (d.getDayOfWeek() != DayOfWeek.MONDAY) d = d.plusDays(1);
        return d;
    }

    @BeforeEach
    void setUp() {
        hours = mock(BusinessHoursApi.class);
        staff = mock(StaffDirectoryApi.class);
        timeOff = mock(TimeOffApi.class);
        validator = new BookingScheduleValidator(hours, staff, timeOff);

        // Business open Mon 09:00–17:00; staff 7 works Mon 10:00–16:00; no time-off.
        when(hours.hoursForDate(eq(1L), any())).thenReturn(new BusinessDayHours(
                1L, LocalTime.of(9, 0), LocalTime.of(17, 0), java.util.Set.of(DayOfWeek.MONDAY)));
        when(staff.findStaff(7L)).thenReturn(java.util.Optional.of(new StaffInfo(
                7L, 1L, "Alex",
                Map.of(DayOfWeek.MONDAY, LocalTime.of(10, 0)),
                Map.of(DayOfWeek.MONDAY, LocalTime.of(16, 0)))));
        when(timeOff.timeOffFor(anyLong(), any(), any())).thenReturn(List.of());
    }

    @Test
    @DisplayName("a slot inside business + staff hours with no time-off passes")
    void validSlotPasses() {
        assertThatCode(() -> validator.validate(1L, 7L, monday, LocalTime.of(11, 0), LocalTime.of(12, 0)))
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("a closed day is rejected (422)")
    void closedDayRejected() {
        LocalDate sunday = monday.minusDays(1);
        when(hours.hoursForDate(eq(1L), eq(sunday))).thenReturn(new BusinessDayHours(
                1L, LocalTime.of(9, 0), LocalTime.of(17, 0), java.util.Set.of(DayOfWeek.MONDAY)));
        assertThatThrownBy(() -> validator.validate(1L, 7L, sunday, LocalTime.of(11, 0), LocalTime.of(12, 0)))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("422");
    }

    @Test
    @DisplayName("before opening hours is rejected")
    void beforeOpeningRejected() {
        assertThatThrownBy(() -> validator.validate(1L, 7L, monday, LocalTime.of(8, 0), LocalTime.of(9, 0)))
                .isInstanceOf(ResponseStatusException.class);
    }

    @Test
    @DisplayName("outside the staff member's working hours is rejected")
    void outsideStaffHoursRejected() {
        // 16:30–17:00 is within business hours but after staff finishes at 16:00
        assertThatThrownBy(() -> validator.validate(1L, 7L, monday, LocalTime.of(16, 30), LocalTime.of(17, 0)))
                .isInstanceOf(ResponseStatusException.class);
    }

    @Test
    @DisplayName("a slot overlapping staff time-off is rejected")
    void timeOffRejected() {
        when(timeOff.timeOffFor(eq(7L), any(), any())).thenReturn(List.of(
                new TimeOffPeriod(7L, monday, monday, LocalTime.of(11, 30), LocalTime.of(13, 0), false)));
        assertThatThrownBy(() -> validator.validate(1L, 7L, monday, LocalTime.of(11, 0), LocalTime.of(12, 0)))
                .isInstanceOf(ResponseStatusException.class);
    }

    @Test
    @DisplayName("unknown staff → staff checks are skipped, business rules still apply")
    void unknownStaffSkipsStaffChecks() {
        when(staff.findStaff(99L)).thenReturn(java.util.Optional.empty());
        assertThatCode(() -> validator.validate(1L, 99L, monday, LocalTime.of(11, 0), LocalTime.of(12, 0)))
                .doesNotThrowAnyException();
    }
}
