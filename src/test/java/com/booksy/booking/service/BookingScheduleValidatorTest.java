package com.booksy.booking.service;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.catalog.api.ServiceCatalogApi;
import com.booksy.hours.api.BusinessDayHours;
import com.booksy.hours.api.BusinessHoursApi;
import com.booksy.staff.api.StaffDirectoryApi;
import com.booksy.staff.api.StaffInfo;
import com.booksy.timeoff.api.TimeOffApi;
import com.booksy.timeoff.api.TimeOffPeriod;

/** #47: booking create/update must reject slots outside business/staff hours or on time-off. */
class BookingScheduleValidatorTest {

    private BusinessHoursApi hours;
    private StaffDirectoryApi staff;
    private TimeOffApi timeOff;
    private ServiceCatalogApi catalog;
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
        catalog = mock(ServiceCatalogApi.class);
        var rules = mock(com.booksy.business.api.BusinessBookingRulesApi.class);
        org.mockito.Mockito.lenient().when(rules.rules(org.mockito.ArgumentMatchers.anyLong()))
                .thenReturn(new com.booksy.business.api.BusinessBookingRulesApi.BookingRules(0, 365, true, false));
        validator = new BookingScheduleValidator(hours, staff, timeOff, catalog, rules);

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

    @Test
    @DisplayName("#248: a staff member not assigned to the service is rejected (422)")
    void staffNotAssignedToServiceRejected() {
        when(catalog.assignedStaffIds(5L)).thenReturn(List.of(3L, 9L));
        assertThatThrownBy(() -> validator.assertStaffPerformsService(5L, 7L))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("422");
    }

    @Test
    @DisplayName("#248: an assigned staff member, an unassigned booking, and a service with no assignments all pass")
    void staffPerformsServicePasses() {
        when(catalog.assignedStaffIds(5L)).thenReturn(List.of(7L, 9L));
        assertThatCode(() -> validator.assertStaffPerformsService(5L, 7L)).doesNotThrowAnyException();
        assertThatCode(() -> validator.assertStaffPerformsService(5L, 0L)).doesNotThrowAnyException(); // unassigned
        when(catalog.assignedStaffIds(6L)).thenReturn(List.of());
        assertThatCode(() -> validator.assertStaffPerformsService(6L, 7L)).doesNotThrowAnyException(); // open service
    }

    @Test
    @DisplayName("a weekday with no business_hours row (absent from openDays, as availability sees it) is a CLOSED_DAY conflict")
    void dayWithoutHoursRowIsClosed() {
        LocalDate tuesday = monday.plusDays(1); // the setUp business only lists Monday as open
        var found = validator.collect(1L, 7L, tuesday, LocalTime.of(11, 0), LocalTime.of(12, 0));
        org.assertj.core.api.Assertions.assertThat(found)
                .anyMatch(c -> "CLOSED_DAY".equals(c.type()));
    }
}
