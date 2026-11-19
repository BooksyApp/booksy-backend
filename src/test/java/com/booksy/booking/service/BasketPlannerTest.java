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
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.booksy.booking.model.Appointment;
import com.booksy.booking.repository.AppointmentRepository;
import com.booksy.booking.service.BasketPlanner.Ctx;
import com.booksy.booking.service.BasketPlanner.Item;
import com.booksy.booking.service.BasketPlanner.Plan;
import com.booksy.catalog.api.ServiceCatalogApi;
import com.booksy.catalog.api.ServiceInfo;
import com.booksy.hours.api.BusinessDayHours;
import com.booksy.hours.api.BusinessHoursApi;
import com.booksy.staff.api.StaffDirectoryApi;
import com.booksy.staff.api.StaffInfo;
import com.booksy.timeoff.api.TimeOffApi;

/**
 * The multi-service basket against the REAL slot calculator. Salon 5, Monday 09:00-17:00.
 * Service 1 "Hair" (60) is done by 7 and 6; service 2 "Nails" (30) only by 8; service 3 "Brows" (15) by 7 and 8.
 */
class BasketPlannerTest {

    private AppointmentRepository appointments;
    private BasketPlanner planner;
    private final List<Appointment> booked = new ArrayList<>();
    private final LocalDate day = nextMonday();
    private final Map<Long, Integer> mins = Map.of(1L, 60, 2L, 30, 3L, 15);

    private static LocalDate nextMonday() {
        LocalDate d = LocalDate.now().plusDays(1);
        while (d.getDayOfWeek() != DayOfWeek.MONDAY) d = d.plusDays(1);
        return d;
    }

    @BeforeEach
    void setUp() {
        ServiceCatalogApi catalog = mock(ServiceCatalogApi.class);
        StaffDirectoryApi staff = mock(StaffDirectoryApi.class);
        BusinessHoursApi hours = mock(BusinessHoursApi.class);
        TimeOffApi timeOff = mock(TimeOffApi.class);
        appointments = mock(AppointmentRepository.class);
        AvailabilityCalculationService calc = new AvailabilityCalculationService(catalog, staff, hours, timeOff,
                appointments, mock(org.springframework.jdbc.core.JdbcTemplate.class));
        planner = new BasketPlanner(calc);
        when(catalog.findService(1)).thenReturn(Optional.of(new ServiceInfo(1, 5L, "Hair", 60, 0, 0, 0, 0, 0)));
        when(catalog.findService(2)).thenReturn(Optional.of(new ServiceInfo(2, 5L, "Nails", 30, 0, 0, 0, 0, 0)));
        when(catalog.findService(3)).thenReturn(Optional.of(new ServiceInfo(3, 5L, "Brows", 15, 0, 0, 0, 0, 0)));
        when(catalog.assignedStaffIds(1)).thenReturn(List.of(7L, 6L));
        when(catalog.assignedStaffIds(2)).thenReturn(List.of(8L));
        when(catalog.assignedStaffIds(3)).thenReturn(List.of(7L, 8L));
        for (long id : new long[] {6, 7, 8}) {
            when(staff.findStaff(id)).thenReturn(Optional.of(new StaffInfo(id, 10L, "S" + id,
                    Map.of(DayOfWeek.MONDAY, LocalTime.of(9, 0)), Map.of(DayOfWeek.MONDAY, LocalTime.of(17, 0)))));
        }
        when(hours.hoursForDate(eq(5L), any())).thenReturn(new BusinessDayHours(
                5L, LocalTime.of(9, 0), LocalTime.of(17, 0), Set.of(DayOfWeek.MONDAY)));
        when(timeOff.timeOffFor(anyLong(), any(), any())).thenReturn(List.of());
        when(appointments.findByBusinessIdAndAppointmentDate(anyLong(), any())).thenAnswer(i -> booked);
    }

    private Ctx ctx(boolean parallel, Set<String> banned) {
        return new Ctx(5, day, null, false, parallel, ids -> ids, (s, st) -> mins.get(s), banned);
    }

    private void busy(int staffId, int serviceId, String from, String to) {
        booked.add(new Appointment(100L + booked.size(), 5, staffId, null, serviceId, day,
                LocalTime.parse(from), LocalTime.parse(to), "CONFIRMED"));
    }

    @Test
    void aDoesHairThenBDoesNailsBackToBack() {
        Plan p = planner.plan(ctx(false, Set.of()), List.of(new Item(1, 7L), new Item(2, null)),
                LocalTime.of(9, 0)).orElseThrow();
        assertThat(p.segments()).extracting(s -> s.staffId()).containsExactly(7L, 8L);
        assertThat(p.segments().get(0).end()).isEqualTo(LocalTime.of(10, 0));
        assertThat(p.segments().get(1).start()).isEqualTo(LocalTime.of(10, 0));
        assertThat(p.end()).isEqualTo(LocalTime.of(10, 30));
        assertThat(p.parallel()).isFalse();
    }

    @Test
    void theWholeChainMustFitSoAnOccupiedSecondMasterRemovesTheStart() {
        busy(8, 2, "10:00", "10:30");   // only Nails master is busy right when Hair ends
        List<Plan> plans = planner.plans(ctx(false, Set.of()), List.of(new Item(1, 7L), new Item(2, null)), 15);
        assertThat(plans).extracting(p -> p.start()).doesNotContain(LocalTime.of(9, 0));
        assertThat(plans).isNotEmpty();
    }

    @Test
    void sameMasterKeepsGoingWhenTheyCanDoBothAndNobodyIsPinned() {
        Plan p = planner.plan(ctx(false, Set.of()), List.of(new Item(1, null), new Item(3, null)),
                LocalTime.of(9, 0)).orElseThrow();
        assertThat(p.segments().get(1).staffId()).isEqualTo(p.segments().get(0).staffId());
        assertThat(p.segments().get(1).start()).isEqualTo(p.segments().get(0).end());
    }

    @Test
    void anItemTheChosenMasterCannotDoIsReportedWithWhoCan() {
        var issues = planner.issues(ctx(false, Set.of()), List.of(new Item(2, 7L), new Item(1, 7L)));
        assertThat(issues).hasSize(1);
        assertThat(issues.get(0).code()).isEqualTo("STAFF_CANNOT_DO");
        assertThat(issues.get(0).staffWhoCan()).containsExactly(8L);
    }

    @Test
    void parallelOnlyWhenTheSalonAllowsIt() {
        List<Item> items = List.of(new Item(1, 7L), new Item(2, null));
        Plan off = planner.plan(ctx(false, Set.of()), items, LocalTime.of(9, 0)).orElseThrow();
        Plan on = planner.plan(ctx(true, Set.of()), items, LocalTime.of(9, 0)).orElseThrow();
        assertThat(off.parallel()).isFalse();
        assertThat(on.parallel()).isTrue();
        assertThat(on.segments().get(1).start()).isEqualTo(LocalTime.of(9, 0));
        assertThat(on.end()).isEqualTo(LocalTime.of(10, 0));
    }

    @Test
    void aBannedMasterIsSkippedForAnAnyItem() {
        Plan p = planner.plan(ctx(false, Set.of("0:7")), List.of(new Item(1, null)), LocalTime.of(9, 0)).orElseThrow();
        assertThat(p.segments().get(0).staffId()).isEqualTo(6L);
    }

    @Test
    void whenTheDayIsFullTheNearestDayThatFitsIsOffered() {
        busy(8, 2, "09:00", "17:00");   // the only Nails master is booked solid today
        var items = List.of(new Item(1, null), new Item(2, null));
        assertThat(planner.plans(ctx(false, Set.of()), items, 15)).isEmpty();
        // Following Monday is a working day in this fixture only if hours say so; every day here resolves to
        // the same Monday hours, so the search finds the next day with a free Nails master.
        assertThat(planner.nearestDate(ctx(false, Set.of()), items, day.plusDays(1), 21)).isPresent();
    }
}
