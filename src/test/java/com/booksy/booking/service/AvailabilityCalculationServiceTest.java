package com.booksy.booking.service;

import static org.assertj.core.api.Assertions.assertThat;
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

import com.booksy.booking.dto.DailySlots;
import com.booksy.booking.dto.ServiceAvailability;
import com.booksy.booking.model.Appointment;
import com.booksy.booking.repository.AppointmentRepository;
import com.booksy.catalog.api.ServiceCatalogApi;
import com.booksy.catalog.api.ServiceInfo;
import com.booksy.hours.api.BusinessDayHours;
import com.booksy.hours.api.BusinessHoursApi;
import com.booksy.staff.api.StaffDirectoryApi;
import com.booksy.staff.api.StaffInfo;
import com.booksy.timeoff.api.TimeOffApi;
import com.booksy.timeoff.api.TimeOffPeriod;

/**
 * #62/#63: the availability engine now calls in-process module api beans instead of
 * dead WebClient hosts, and returns real data instead of the empty circuit-breaker
 * fallback it always produced before.
 */
class AvailabilityCalculationServiceTest {

    private ServiceCatalogApi catalog;
    private StaffDirectoryApi staff;
    private BusinessHoursApi hours;
    private TimeOffApi timeOff;
    private AppointmentRepository appointments;
    private AvailabilityCalculationService svc;

    // A weekday we can safely use for "tomorrow-style" assertions.
    private final LocalDate day = nextMonday();

    private static LocalDate nextMonday() {
        LocalDate d = LocalDate.now().plusDays(1);
        while (d.getDayOfWeek() != DayOfWeek.MONDAY) d = d.plusDays(1);
        return d;
    }

    @BeforeEach
    void setUp() {
        catalog = mock(ServiceCatalogApi.class);
        staff = mock(StaffDirectoryApi.class);
        hours = mock(BusinessHoursApi.class);
        timeOff = mock(TimeOffApi.class);
        appointments = mock(AppointmentRepository.class);
        // The minimum-notice lookup; an empty answer keeps the 30-minute default these
        // tests were written against.
        svc = new AvailabilityCalculationService(catalog, staff, hours, timeOff, appointments,
                mock(org.springframework.jdbc.core.JdbcTemplate.class));

        when(catalog.findService(1)).thenReturn(java.util.Optional.of(
                new ServiceInfo(1, 5L, "Cut", 60, 0, 0, 0, 0, 0))); // the studio queried below
        when(catalog.assignedStaffIds(1)).thenReturn(List.of(7L));
        when(staff.findStaff(7L)).thenReturn(java.util.Optional.of(new StaffInfo(
                7L, 10L, "Alex",
                Map.of(DayOfWeek.MONDAY, LocalTime.of(9, 0)),
                Map.of(DayOfWeek.MONDAY, LocalTime.of(17, 0)))));
        when(hours.hoursForDate(eq(5L), any())).thenReturn(new BusinessDayHours(
                5L, LocalTime.of(9, 0), LocalTime.of(17, 0),
                java.util.Set.of(DayOfWeek.MONDAY)));
        when(timeOff.timeOffFor(anyLong(), any(), any())).thenReturn(List.of());
        when(appointments.findByBusinessIdAndAppointmentDate(anyLong(), any())).thenReturn(List.of());
    }

    @Test
    @DisplayName("visibility: a hidden member is never offered, assigned or as the studio fallback")
    void hiddenStaffIsNeverOffered() {
        when(staff.findStaff(7L)).thenReturn(java.util.Optional.of(new StaffInfo(
                7L, 10L, "Owner",
                Map.of(DayOfWeek.MONDAY, LocalTime.of(9, 0)),
                Map.of(DayOfWeek.MONDAY, LocalTime.of(17, 0)), false)));
        when(staff.activeStaff(5L)).thenReturn(List.of());   // the directory drops hidden members

        assertThat(svc.staffForService(5, 1)).isEmpty();
        assertThat(svc.calculateDailySlots(5, 1, day, 7).getAvailableSlots()).isEmpty();
        assertThat(svc.calculateDailySlots(5, 1, day, null).getAvailableSlots()).isEmpty();
    }

    @Test
    @DisplayName("visibility: making the owner visible again puts him back in availability")
    void visibleOwnerAppearsInAvailability() {
        assertThat(svc.staffForService(5, 1)).extracting(m -> m.getId()).containsExactly(7);
        assertThat(svc.calculateDailySlots(5, 1, day, 7).getAvailableSlots()).contains("09:00");
    }

    @Test
    @DisplayName("slots: a fully-open day yields real hourly start times (not the empty fallback)")
    void openDayYieldsSlots() {
        DailySlots slots = svc.calculateDailySlots(5, 1, day, null);

        assertThat(slots.getAvailableSlots()).contains("09:00", "12:00", "16:00");
        assertThat(slots.getAvailableSlots()).doesNotContain("16:30"); // 60-min service can't finish by 17:00
    }

    @Test
    @DisplayName("slots: a booked 10:00–11:00 appointment removes exactly that start time")
    void bookedAppointmentBlocksItsSlot() {
        Appointment booked = new Appointment(1L, 5, 7, null, 1, day,
                LocalTime.of(10, 0), LocalTime.of(11, 0), "CONFIRMED");
        when(appointments.findByBusinessIdAndAppointmentDate(eq(5L), eq(day))).thenReturn(List.of(booked));

        DailySlots slots = svc.calculateDailySlots(5, 1, day, null);

        assertThat(slots.getAvailableSlots()).contains("09:00", "11:00");
        assertThat(slots.getAvailableSlots()).doesNotContain("10:00");
    }

    @Test
    @DisplayName("slots: full-day time-off empties the day")
    void fullDayTimeOffEmptiesDay() {
        when(timeOff.timeOffFor(eq(7L), any(), any())).thenReturn(List.of(
                new TimeOffPeriod(7L, day, day, null, null, true)));

        assertThat(svc.calculateDailySlots(5, 1, day, null).getAvailableSlots()).isEmpty();
    }

    @Test
    @DisplayName("availability: an open weekday reports the staff member as available")
    void availabilityReportsStaff() {
        ServiceAvailability a = svc.calculateServiceAvailability(5, 1, 8);

        assertThat(a.getAvailableDates()).as("#146: exactly daysAhead dates, not daysAhead+1").hasSize(8);
        assertThat(a.getServiceName()).isEqualTo("Cut");
        assertThat(a.getAvailableDates()).anySatisfy(d -> {
            if (d.getDate().equals(day.toString())) {
                assertThat(d.isHasAvailability()).isTrue();
                assertThat(d.getAvailableMasterIds()).contains(7);
            }
        });
    }

    @Test
    @DisplayName("no assigned staff and no active staff → empty, no exception")
    void noStaffIsEmpty() {
        when(catalog.assignedStaffIds(1)).thenReturn(List.of());
        when(staff.activeStaff(anyLong())).thenReturn(List.of());

        assertThat(svc.calculateDailySlots(5, 1, day, null).getAvailableSlots()).isEmpty();
        assertThat(svc.calculateServiceAvailability(5, 1, 3).getAvailableMasters()).isEmpty();
    }

    @Test
    void anotherSalonsServiceHasNoTimesHere() {
        when(catalog.findService(2)).thenReturn(java.util.Optional.of(
                new ServiceInfo(2, 99L, "Elsewhere", 60, 0, 0, 0, 0, 0)));
        LocalDate day = LocalDate.now().plusDays(7);
        assertThat(svc.calculateDailySlots(5, 2, day, null).getAvailableSlots()).isEmpty();
        assertThat(svc.staffForService(5, 2)).isEmpty();
    }
}
