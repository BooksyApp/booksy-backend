package com.booksy.booking.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.booksy.booking.model.Appointment;
import com.booksy.booking.repository.AppointmentRepository;
import com.booksy.booking.service.PackagePlanner.Def;
import com.booksy.booking.service.PackagePlanner.Step;
import com.booksy.catalog.api.ServiceCatalogApi;
import com.booksy.catalog.api.ServiceInfo;
import com.booksy.hours.api.BusinessDayHours;
import com.booksy.hours.api.BusinessHoursApi;
import com.booksy.staff.api.StaffDirectoryApi;
import com.booksy.staff.api.StaffInfo;
import com.booksy.timeoff.api.TimeOffApi;

/**
 * FG-W3-01: package availability, run against the REAL slot calculator (only its module apis are
 * mocked), so the package list is proven to agree with the single-service rules.
 *
 * <p>Salon 5, Monday 09:00-17:00. Service 1 "Hair" (60 min) is done by stylists 7 and 6, service 2
 * "Makeup" (30 min) by artists 8 and 9.
 */
class PackagePlannerTest {

    private ServiceCatalogApi catalog;
    private StaffDirectoryApi staff;
    private AppointmentRepository appointments;
    private PackagePlanner planner;
    private final List<Appointment> booked = new ArrayList<>();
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
        BusinessHoursApi hours = mock(BusinessHoursApi.class);
        TimeOffApi timeOff = mock(TimeOffApi.class);
        appointments = mock(AppointmentRepository.class);
        AvailabilityCalculationService calc = new AvailabilityCalculationService(catalog, staff, hours, timeOff,
                appointments, mock(org.springframework.jdbc.core.JdbcTemplate.class));
        planner = new PackagePlanner(mock(org.springframework.jdbc.core.JdbcTemplate.class), calc);

        when(catalog.findService(1)).thenReturn(Optional.of(new ServiceInfo(1, 5L, "Hair", 60, 0, 0, 0, 0, 0)));
        when(catalog.findService(2)).thenReturn(Optional.of(new ServiceInfo(2, 5L, "Makeup", 30, 0, 0, 0, 0, 0)));
        when(catalog.assignedStaffIds(1)).thenReturn(List.of(7L, 6L));
        when(catalog.assignedStaffIds(2)).thenReturn(List.of(8L, 9L));
        for (long id : new long[] {6, 7, 8, 9}) {
            when(staff.findStaff(id)).thenReturn(Optional.of(new StaffInfo(id, 10L, "S" + id,
                    Map.of(DayOfWeek.MONDAY, LocalTime.of(9, 0)), Map.of(DayOfWeek.MONDAY, LocalTime.of(17, 0)))));
        }
        when(hours.hoursForDate(eq(5L), any())).thenReturn(new BusinessDayHours(
                5L, LocalTime.of(9, 0), LocalTime.of(17, 0), java.util.Set.of(DayOfWeek.MONDAY)));
        when(timeOff.timeOffFor(anyLong(), any(), any())).thenReturn(List.of());
        when(appointments.findByBusinessIdAndAppointmentDate(anyLong(), any())).thenAnswer(i -> booked);
    }

    private void busy(int staffId, int serviceId, String from, String to) {
        booked.add(new Appointment(100L + booked.size(), 5, staffId, null, serviceId, day,
                LocalTime.parse(from), LocalTime.parse(to), "CONFIRMED"));
    }

    private static Step step(int index, long service, Long staffId, boolean parallel, int minutes, int offset) {
        return new Step(index, service, "svc" + service, staffId, parallel, minutes, offset, BigDecimal.TEN);
    }

    /** Hair 60 then Makeup 30, one after the other. */
    private Def sequential(Long makeupStaff) {
        return new Def(50, 5, "Bridal", 6, 15,
                List.of(step(0, 1, null, false, 60, 0), step(1, 2, makeupStaff, false, 30, 60)), 90);
    }

    /** Hair 60 with Makeup 30 alongside it. */
    private Def parallel() {
        return new Def(50, 5, "Bridal", 6, 15,
                List.of(step(0, 1, null, false, 60, 0), step(1, 2, null, true, 30, 0)), 60);
    }

    @Test
    @DisplayName("sequential: a start is offered only if the LAST step still fits before closing")
    void sequentialFitsWholeChain() {
        List<String> slots = planner.slots(sequential(null), day, 1, null, false);

        assertThat(slots).contains("09:00", "12:00", "15:30");
        assertThat(slots).doesNotContain("16:00");   // hair 16:00-17:00 fits, makeup 17:00-17:30 does not
    }

    @Test
    @DisplayName("sequential: the second step's window is checked, not only the first")
    void sequentialSecondStepBusy() {
        // Both makeup artists are taken 10:30-11:00, which is exactly the makeup window of a 09:30 start.
        busy(8, 2, "10:30", "11:00");
        busy(9, 2, "10:30", "11:00");

        List<String> slots = planner.slots(sequential(null), day, 1, null, false);

        assertThat(slots).doesNotContain("09:30");
        assertThat(slots).contains("09:00", "10:00");
    }

    @Test
    @DisplayName("sequential: any-specialist falls to the free artist; a required one that is busy blocks the start")
    void anySpecialistVersusRequired() {
        busy(8, 2, "10:30", "11:00");

        assertThat(planner.slots(sequential(null), day, 1, null, false)).contains("09:30");
        assertThat(planner.slots(sequential(8L), day, 1, null, false)).doesNotContain("09:30");
        PackagePlanner.Plan plan = planner.plan(sequential(null), day, LocalTime.of(9, 30), 1, null, false).orElseThrow();
        assertThat(plan.segments()).extracting(PackagePlanner.Segment::staffId).last().isEqualTo(9L);
        assertThat(plan.end()).isEqualTo(LocalTime.of(11, 0));
    }

    @Test
    @DisplayName("parallel: both steps start together, so the package is as long as the longest step")
    void parallelSteps() {
        List<String> slots = planner.slots(parallel(), day, 1, null, false);

        assertThat(slots).contains("16:00");   // hair and makeup both end by 17:00
        PackagePlanner.Plan plan = planner.plan(parallel(), day, LocalTime.of(10, 0), 1, null, false).orElseThrow();
        assertThat(plan.segments()).hasSize(2);
        assertThat(plan.segments()).allSatisfy(s -> assertThat(s.start()).isEqualTo(LocalTime.of(10, 0)));
        assertThat(plan.segments()).extracting(PackagePlanner.Segment::end)
                .containsExactly(LocalTime.of(11, 0), LocalTime.of(10, 30));
    }

    @Test
    @DisplayName("parallel conflict: every hair stylist busy at the start closes that start")
    void parallelConflict() {
        busy(7, 1, "10:00", "11:00");
        busy(6, 1, "10:00", "11:00");

        List<String> slots = planner.slots(parallel(), day, 1, null, false);

        assertThat(slots).doesNotContain("10:00", "10:15", "10:30");
        assertThat(slots).contains("09:00", "11:00");
    }

    @Test
    @DisplayName("party of 2: needs two hair stylists at once - one free stylist is not enough")
    void partyNeedsParallelSpecialists() {
        assertThat(planner.slots(parallel(), day, 2, null, false)).contains("10:00");

        busy(6, 1, "10:00", "11:00");   // only stylist 7 left at 10:00

        assertThat(planner.slots(parallel(), day, 2, null, false)).doesNotContain("10:00");
        assertThat(planner.slots(parallel(), day, 1, null, false)).contains("10:00");
    }

    @Test
    @DisplayName("party: people are spread over different specialists, never the same one twice at once")
    void partySpreadsOverStaff() {
        PackagePlanner.Plan plan = planner.plan(parallel(), day, LocalTime.of(10, 0), 2, null, false).orElseThrow();

        assertThat(plan.segments()).hasSize(4);
        assertThat(plan.segments().stream().filter(s -> s.step() == 0).map(PackagePlanner.Segment::staffId).distinct())
                .hasSize(2);
        assertThat(plan.segments().stream().filter(s -> s.step() == 1).map(PackagePlanner.Segment::staffId).distinct())
                .hasSize(2);
    }

    @Test
    @DisplayName("party size beyond the package's own limit is refused")
    void partyCap() {
        Def small = new Def(50, 5, "Duo", 2, 15, parallel().steps(), 60);

        org.junit.jupiter.api.Assertions.assertThrows(org.springframework.web.server.ResponseStatusException.class,
                () -> planner.slots(small, day, 3, null, false));
        org.junit.jupiter.api.Assertions.assertThrows(org.springframework.web.server.ResponseStatusException.class,
                () -> planner.slots(small, day, 0, null, false));
    }

    @Test
    @DisplayName("price of a package is the sum of its steps, per person")
    void priceIsSum() {
        assertThat(PackagePlanner.listTotal(sequential(null), 1)).isEqualByComparingTo("20");
        assertThat(PackagePlanner.listTotal(sequential(null), 3)).isEqualByComparingTo("60");
    }

    @Test
    @DisplayName("party + required specialist: parallel is tried first, then that specialist serves people one after another")
    void requiredSpecialistServesPartySequentially() {
        Def def = new Def(50, 5, "Bridal", 6, 15,
                List.of(step(0, 1, null, false, 60, 0), step(1, 2, 8L, true, 30, 0)), 60);

        assertThat(planner.slots(def, day, 2, null, false)).contains("10:00");
        PackagePlanner.Plan plan = planner.plan(def, day, LocalTime.of(10, 0), 2, null, false).orElseThrow();

        List<PackagePlanner.Segment> makeup = plan.segments().stream().filter(s -> s.step() == 1).toList();
        assertThat(makeup).extracting(PackagePlanner.Segment::staffId).containsOnly(8L);
        assertThat(makeup).extracting(PackagePlanner.Segment::start)
                .containsExactly(LocalTime.of(10, 0), LocalTime.of(10, 30));   // person 1 waits for artist 8
        assertThat(plan.end()).isEqualTo(LocalTime.of(11, 0));
        // a party of one is unchanged: parallel, no wait
        assertThat(planner.plan(def, day, LocalTime.of(10, 0), 1, null, false).orElseThrow().segments())
                .allSatisfy(s -> assertThat(s.start()).isEqualTo(LocalTime.of(10, 0)));
    }

    @Test
    @DisplayName("party + required specialist after a sequential step: later steps follow the delay and the plan ends later")
    void requiredSpecialistDelayMovesPlanEnd() {
        PackagePlanner.Plan plan = planner.plan(sequential(8L), day, LocalTime.of(10, 0), 2, null, false).orElseThrow();

        List<PackagePlanner.Segment> makeup = plan.segments().stream().filter(s -> s.step() == 1).toList();
        assertThat(makeup).extracting(PackagePlanner.Segment::start)
                .containsExactly(LocalTime.of(11, 0), LocalTime.of(11, 30));
        assertThat(plan.end()).isEqualTo(LocalTime.of(12, 0));
    }

    @Test
    @DisplayName("party + required specialist: a start is refused when the waiting person would run past closing")
    void requiredSpecialistDelayRespectsClosing() {
        // sequential(8): person 1's makeup is 16:30-17:00 for a 15:30 start only if artist 8 is free then
        assertThat(planner.slots(sequential(8L), day, 2, null, false)).contains("15:00");
        assertThat(planner.slots(sequential(8L), day, 2, null, false)).doesNotContain("15:30", "16:00");
    }
}
