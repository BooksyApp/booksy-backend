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
    private org.springframework.jdbc.core.JdbcTemplate jdbc;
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
        jdbc = mock(org.springframework.jdbc.core.JdbcTemplate.class);
        AvailabilityCalculationService calc = new AvailabilityCalculationService(catalog, staff, hours, timeOff,
                appointments, jdbc);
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
    void withParallelAllowedTheVisitStaysBackToBackWhenThatFits() {
        // The founder's two-service booking: the salon allows parallel work and every slot used to be offered as
        // "both at once" (09:00-09:45 for 45 + 45 minutes). Back to back is the visit the customer asked for.
        List<Item> items = List.of(new Item(1, 7L), new Item(2, null));
        Plan on = planner.plan(ctx(true, Set.of()), items, LocalTime.of(9, 0)).orElseThrow();
        assertThat(on.parallel()).isFalse();
        assertThat(on.segments().get(1).start()).isEqualTo(LocalTime.of(10, 0));
        assertThat(on.end()).isEqualTo(LocalTime.of(10, 30));
    }

    @Test
    void parallelIsTheFallbackNearClosingAndOnlyWhenTheSalonAllowsIt() {
        // 16:15: Hair 60 + Nails 30 back to back ends 17:45, after closing (17:00); together it ends 17:15... also
        // too late; 16:00 together ends 17:00 and fits.
        List<Item> items = List.of(new Item(1, 7L), new Item(2, null));
        assertThat(planner.plan(ctx(false, Set.of()), items, LocalTime.of(16, 0))).isEmpty();
        Plan on = planner.plan(ctx(true, Set.of()), items, LocalTime.of(16, 0)).orElseThrow();
        assertThat(on.parallel()).isTrue();
        assertThat(on.segments().get(1).start()).isEqualTo(LocalTime.of(16, 0));
        assertThat(on.end()).isEqualTo(LocalTime.of(17, 0));
    }

    @Test
    void twoServicesOfOneCategoryAreNeverRunTogether() {
        // Hair (1) and Brows (3) put in one category: at 16:00 only "together" would fit, so the start is refused.
        when(jdbc.queryForList(org.mockito.ArgumentMatchers.contains("category_id"), eq(Long.class), eq(1L)))
                .thenReturn(List.of(40L));
        when(jdbc.queryForList(org.mockito.ArgumentMatchers.contains("category_id"), eq(Long.class), eq(3L)))
                .thenReturn(List.of(40L));
        busy(7, 1, "16:00", "17:00");   // 7 is busy, so 6 does Hair and 8 does Brows
        List<Item> items = List.of(new Item(1, 6L), new Item(3, 8L));
        assertThat(planner.plan(ctx(true, Set.of()), items, LocalTime.of(16, 0))).isEmpty();
        // a different category may overlap
        when(jdbc.queryForList(org.mockito.ArgumentMatchers.contains("category_id"), eq(Long.class), eq(3L)))
                .thenReturn(List.of(41L));
        assertThat(planner.plan(ctx(true, Set.of()), items, LocalTime.of(16, 0))).isPresent();
    }

    @Test
    void theSameServiceTwiceIsNeverRunTogether() {
        List<Item> items = List.of(new Item(1, 6L), new Item(1, 7L));
        assertThat(planner.plan(ctx(true, Set.of()), items, LocalTime.of(16, 0))).isEmpty();
        Plan p = planner.plan(ctx(true, Set.of()), items, LocalTime.of(9, 0)).orElseThrow();
        assertThat(p.parallel()).isFalse();
    }

    @Test
    void anItemPinnedToTheShownMasterIsBookedAsTheSystemsChoice() {
        Plan p = planner.plan(ctx(false, Set.of()), List.of(new Item(1, 6L, true), new Item(2, 8L, false)),
                LocalTime.of(9, 0)).orElseThrow();
        assertThat(p.segments()).extracting(s -> s.staffId()).containsExactly(6L, 8L);
        assertThat(p.segments()).extracting(s -> s.autoAssigned()).containsExactly(true, false);
    }

    @Test
    void theOnlyMasterForTheSecondServiceIsNotUsedUpByTheFirst() {
        // Brows (3) by 7 or 8, then Nails (2) only by 8. 8 is busy 09:15-09:30, so Brows by 8 then Nails by 8
        // does not fit at 09:00 (Nails would be 09:15-09:45): the search must give Brows to 7.
        busy(8, 2, "09:00", "09:15");
        Plan p = planner.plan(ctx(false, Set.of()), List.of(new Item(3, null), new Item(2, null)), LocalTime.of(9, 15))
                .orElseThrow();
        assertThat(p.segments()).extracting(s -> s.staffId()).containsExactly(7L, 8L);
        assertThat(p.segments().get(1).start()).isEqualTo(LocalTime.of(9, 30));
    }

    @Test
    void everyOfferedSlotIsAcceptedByTheSamePlannerAtThatStart() {
        busy(8, 2, "11:00", "12:00");
        busy(7, 1, "13:00", "14:00");
        List<Item> items = List.of(new Item(1, null), new Item(2, null), new Item(3, null));
        for (boolean parallel : new boolean[] {false, true}) {
            List<Plan> plans = planner.plans(ctx(parallel, Set.of()), items, 15);
            assertThat(plans).isNotEmpty();
            for (Plan p : plans) {
                assertThat(planner.plan(ctx(parallel, Set.of()), items, p.start())).contains(p);
                assertThat(p.end()).isBeforeOrEqualTo(LocalTime.of(17, 0));
                // nobody twice at once, and every segment inside the day
                for (var a : p.segments()) {
                    for (var b : p.segments()) {
                        if (a != b && a.staffId() == b.staffId()) {
                            assertThat(a.end().isAfter(b.start()) && b.end().isAfter(a.start())).isFalse();
                        }
                    }
                }
            }
        }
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

    // ---- M-14: the offered times do not depend on the order the services were ticked ----

    @Test
    void aStartTheGivenOrderCannotServeIsOfferedInTheOtherOrderAndFlaggedReordered() {
        busy(8, 2, "10:00", "10:30");   // Nails master is taken right when Hair would end
        List<Item> items = List.of(new Item(1, 7L), new Item(2, 8L));   // Hair, then Nails
        assertThat(planner.plan(ctx(false, Set.of()), items, LocalTime.of(9, 0))).isEmpty();   // old behaviour

        Plan p = planner.plan(ctx(false, Set.of()), items, LocalTime.of(9, 0), null, true).orElseThrow();

        assertThat(p.reordered()).isTrue();
        assertThat(p.segments()).extracting(s -> s.serviceId()).containsExactly(2L, 1L);   // running order
        assertThat(p.segments()).extracting(s -> s.index()).containsExactly(1, 0);         // request index kept
        assertThat(p.segments().get(0).start()).isEqualTo(LocalTime.of(9, 0));
        assertThat(p.end()).isEqualTo(LocalTime.of(10, 30));
        // the client may send the items in the order the slot showed: the same plan, now "given"
        Plan again = planner.plan(ctx(false, Set.of()), List.of(items.get(1), items.get(0)), LocalTime.of(9, 0),
                null, true).orElseThrow();
        assertThat(again.reordered()).isFalse();
        assertThat(again.segments()).extracting(s -> s.serviceId()).containsExactly(2L, 1L);
        assertThat(again.start()).isEqualTo(p.start());
        assertThat(again.end()).isEqualTo(p.end());
    }

    @Test
    void theGivenOrderWinsWheneverItFits() {
        List<Item> items = List.of(new Item(1, 7L), new Item(2, 8L));
        Plan p = planner.plan(ctx(false, Set.of()), items, LocalTime.of(9, 0), null, true).orElseThrow();
        assertThat(p.reordered()).isFalse();
        assertThat(p.segments()).extracting(s -> s.serviceId()).containsExactly(1L, 2L);
    }

    @Test
    void aWholeSlotListWithReorderOffersAtLeastEveryStartTheGivenOrderOffers() {
        busy(8, 2, "10:00", "10:30");
        List<Item> items = List.of(new Item(1, 7L), new Item(2, 8L));
        List<Plan> plain = planner.plans(ctx(false, Set.of()), items, 15);
        List<Plan> flexible = planner.plans(ctx(false, Set.of()), items, 15, null, true);
        assertThat(flexible).extracting(Plan::start).containsAll(plain.stream().map(Plan::start).toList());
        assertThat(flexible.size()).isGreaterThan(plain.size());
        // starts the given order serves are unchanged
        for (Plan q : plain) assertThat(flexible).contains(q);
    }

    @Test
    void aComboStaysOneBlockInItsOwnOrderWhenTheOthersAreReordered() {
        busy(8, 2, "10:15", "10:45");   // Nails master busy right after Hair + Brows
        // items: Hair(7) + Brows(7) are one combo (group 0, in that order), Nails(8) is group 1
        List<Item> items = List.of(new Item(1, 7L), new Item(3, 7L), new Item(2, 8L));
        int[] groups = {0, 0, 1};
        assertThat(planner.plan(ctx(false, Set.of()), items, LocalTime.of(9, 0), groups, false)).isEmpty();

        Plan p = planner.plan(ctx(false, Set.of()), items, LocalTime.of(9, 0), groups, true).orElseThrow();

        assertThat(p.segments()).extracting(s -> s.serviceId()).containsExactly(2L, 1L, 3L);   // Nails, then the combo
        assertThat(p.reordered()).isTrue();
        // never split: the combo's two steps are adjacent and keep Hair before Brows
        assertThat(p.segments().get(1).end()).isEqualTo(p.segments().get(2).start());
    }

    @Test
    void moreThanFourBlocksKeepOnlyTheGivenOrder() {
        // five single-service blocks: no permutations are tried (cost guard), so an unfittable order stays unfittable
        busy(8, 2, "10:00", "10:30");
        List<Item> items = List.of(new Item(1, 7L), new Item(2, 8L), new Item(3, 7L), new Item(3, 8L), new Item(3, 7L));
        assertThat(planner.plan(ctx(false, Set.of()), items, LocalTime.of(9, 0), null, true)).isEmpty();
    }
}
