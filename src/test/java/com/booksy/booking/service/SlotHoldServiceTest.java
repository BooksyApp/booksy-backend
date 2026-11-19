package com.booksy.booking.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.booking.dto.DailySlots;
import com.booksy.booking.repository.AppointmentRepository;
import com.booksy.catalog.api.ServiceCatalogApi;
import com.booksy.catalog.api.ServiceInfo;
import com.booksy.hours.api.BusinessDayHours;
import com.booksy.hours.api.BusinessHoursApi;
import com.booksy.staff.api.StaffDirectoryApi;
import com.booksy.staff.api.StaffInfo;
import com.booksy.timeoff.api.TimeOffApi;

/** UX-2: slot holds block other holders, never their owner, and never once expired. */
class SlotHoldServiceTest {

    private static final Instant NOW = Instant.parse("2026-11-16T09:00:00Z");
    private final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
    private final LocalDate day = nextMonday();

    private JdbcTemplate jdbc;
    private SlotHoldService holds;
    private AvailabilityCalculationService availability;

    private static LocalDate nextMonday() {
        LocalDate d = LocalDate.now().plusDays(1);
        while (d.getDayOfWeek() != DayOfWeek.MONDAY) d = d.plusDays(1);
        return d;
    }

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        jdbc = mock(JdbcTemplate.class);
        ServiceCatalogApi catalog = mock(ServiceCatalogApi.class);
        StaffDirectoryApi staff = mock(StaffDirectoryApi.class);
        BusinessHoursApi hours = mock(BusinessHoursApi.class);
        TimeOffApi timeOff = mock(TimeOffApi.class);
        AppointmentRepository appts = mock(AppointmentRepository.class);
        availability = new AvailabilityCalculationService(catalog, staff, hours, timeOff, appts, jdbc);

        when(catalog.findService(1)).thenReturn(java.util.Optional.of(
                new ServiceInfo(1, 5L, "Cut", 60, 0, 0, 0, 0, 0)));
        when(catalog.assignedStaffIds(1)).thenReturn(List.of(7L));
        when(staff.findStaff(7L)).thenReturn(java.util.Optional.of(new StaffInfo(
                7L, 5L, "Alex",
                Map.of(DayOfWeek.MONDAY, LocalTime.of(9, 0)),
                Map.of(DayOfWeek.MONDAY, LocalTime.of(17, 0)))));
        when(hours.hoursForDate(eq(5L), any())).thenReturn(new BusinessDayHours(
                5L, LocalTime.of(9, 0), LocalTime.of(17, 0), java.util.Set.of(DayOfWeek.MONDAY)));
        when(timeOff.timeOffFor(anyLong(), any(), any())).thenReturn(List.of());
        when(appts.findByBusinessIdAndAppointmentDate(anyLong(), any())).thenReturn(List.of());

        // Hold expiry is judged against this clock, not the wall clock: the fixed NOW made
        // "NOW + 120 s" an already-expired hold after 09:02 UTC, so the test failed every evening.
        availability.clock = clock;
        holds = new SlotHoldService(jdbc, availability, catalog, clock);
    }

    private SlotHoldService.HoldRow hold(String holderKey, Instant expires) {
        return new SlotHoldService.HoldRow(UUID.randomUUID(), 5L, 7L, "1", day,
                LocalTime.of(10, 0), LocalTime.of(11, 0), holderKey, expires);
    }

    private void stubHolds(SlotHoldService.HoldRow... rows) {
        when(jdbc.query(contains("FROM slot_holds"), any(RowMapper.class), any(Object[].class)))
                .thenReturn(List.of(rows));
    }

    private List<String> slotsFor(String holderKey) {
        return availability.calculateDailySlots(5, 1, day, null, 0, holderKey).getAvailableSlots();
    }

    @Test
    void anotherHoldersLiveHoldRemovesTheSlot() {
        stubHolds(hold("A", NOW.plusSeconds(120)));

        assertThat(slotsFor("B")).doesNotContain("10:00").contains("09:00", "11:00");
        assertThat(slotsFor(null)).doesNotContain("10:00");
    }

    @Test
    void theSameHolderStillSeesItsOwnSlotAsFree() {
        stubHolds(hold("A", NOW.plusSeconds(120)));

        assertThat(slotsFor("A")).contains("10:00");
    }

    @Test
    void anExpiredHoldIsIgnored() {
        stubHolds(hold("A", NOW.minusSeconds(1)));

        assertThat(slotsFor("B")).contains("10:00");
    }

    @Test
    void bookingIntoSomeoneElsesHeldTimeIs409() {
        stubHolds(hold("A", NOW.plusSeconds(120)));

        assertThatThrownBy(() -> holds.assertNotHeldByOther(5, 7, day, LocalTime.of(10, 0), LocalTime.of(11, 0), "B"))
                .isInstanceOfSatisfying(ResponseStatusException.class, e -> {
                    assertThat(e.getStatusCode().value()).isEqualTo(409);
                    assertThat(e.getReason()).isEqualTo(SlotHoldService.BLOCKED_MESSAGE);
                });
    }

    @Test
    void bookingFromYourOwnHoldOrAnExpiredOneOrAnotherStaffIsFine() {
        stubHolds(hold("A", NOW.plusSeconds(120)), hold("C", NOW.minusSeconds(5)));

        assertThatCode(() -> holds.assertNotHeldByOther(5, 7, day, LocalTime.of(10, 0), LocalTime.of(11, 0), "A"))
                .doesNotThrowAnyException();
        // C's hold has expired: only A's remains, and it does not touch staff 8 or 11:00+.
        assertThatCode(() -> holds.assertNotHeldByOther(5, 8, day, LocalTime.of(10, 0), LocalTime.of(11, 0), "B"))
                .doesNotThrowAnyException();
        assertThatCode(() -> holds.assertNotHeldByOther(5, 7, day, LocalTime.of(11, 0), LocalTime.of(12, 0), "B"))
                .doesNotThrowAnyException();
    }

    @Test
    void consumeDeletesTheHoldForItsOwnerOnly() {
        UUID id = UUID.randomUUID();

        holds.consume(id.toString(), "A");
        holds.consume("not-a-uuid", "A");   // ignored, no exception
        holds.consume(null, "A");

        verify(jdbc).update(contains("DELETE FROM slot_holds WHERE id = ? AND holder_key = ?"), eq(id), eq("A"));
    }

    @Test
    void holdReplacesTheHoldersPreviousOneThenInsertsFiveMinutes() {
        stubHolds();   // nothing else held

        SlotHoldService.HoldResult r = holds.hold(5, List.of(1L), 0, 7, day, LocalTime.of(10, 0), "A");

        verify(jdbc).update("DELETE FROM slot_holds WHERE holder_key = ?", "A");
        verify(jdbc).update(contains("INSERT INTO slot_holds"), eq(r.holdId()), eq(5), eq(7L), eq("1"),
                any(), any(), any(), eq("A"), any());
        assertThat(r.expiresAt()).isEqualTo(NOW.plusSeconds(300));
    }

    @Test
    void holdingATimeSomeoneElseHoldsIs409() {
        stubHolds(hold("A", NOW.plusSeconds(120)));

        assertThatThrownBy(() -> holds.hold(5, List.of(1L), 0, 7, day, LocalTime.of(10, 0), "B"))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode().value()).isEqualTo(409));
    }

    @Test
    void noPreferencePicksAFreeStaffMemberAndStoresIt() {
        stubHolds();

        holds.hold(5, List.of(1L), 0, null, day, LocalTime.of(12, 0), "A");

        verify(jdbc).update(contains("INSERT INTO slot_holds"), any(), eq(5), eq(7L), any(),
                any(), any(), any(), eq("A"), any());
    }

    @Test
    void durationIncludesExtraMinutes() {
        DailySlots s = availability.calculateDailySlots(5, 1, day, 7, 30, "A");
        assertThat(s.getDurationMinutes()).isEqualTo(90);
    }

    @Test
    @org.junit.jupiter.api.DisplayName("FG-W3-01: a package hold takes one row per segment, and one release frees the whole set")
    void packageHoldTakesEverySegment() {
        PackagePlanner planner = mock(PackagePlanner.class);
        PackagePlanner.Def def = new PackagePlanner.Def(50, 5, "Bridal", 6, 15, List.of(), 90);
        when(planner.load(5L, 50L)).thenReturn(java.util.Optional.of(def));
        when(planner.plan(any(), any(), any(), anyInt(), eq("holder-1"), anyBoolean())).thenReturn(java.util.Optional.of(
                new PackagePlanner.Plan(List.of(
                        new PackagePlanner.Segment(0, 0, 1, 7, LocalTime.of(10, 0), LocalTime.of(11, 0)),
                        new PackagePlanner.Segment(0, 1, 2, 8, LocalTime.of(11, 0), LocalTime.of(11, 30))),
                        LocalTime.of(10, 0), LocalTime.of(11, 30))));
        org.springframework.test.util.ReflectionTestUtils.setField(holds, "packagePlanner", planner);

        SlotHoldService.HoldResult r = holds.holdPackage(5, 50, 1, day, LocalTime.of(10, 0), "holder-1", false);

        assertThat(r.holdId()).isNotNull();
        long inserts = org.mockito.Mockito.mockingDetails(jdbc).getInvocations().stream()
                .filter(i -> i.getMethod().getName().equals("update") && String.valueOf(i.getArguments()[0]).contains("INSERT INTO slot_holds"))
                .count();
        assertThat(inserts).isEqualTo(2);
        holds.release(r.holdId(), "holder-1");
        verify(jdbc).update(contains("DELETE FROM slot_holds WHERE holder_key = ? AND EXISTS"),
                eq("holder-1"), eq(r.holdId()), eq("holder-1"));
    }

    @Test
    @org.junit.jupiter.api.DisplayName("FG-W3-01: a package that no longer fits is refused with the usual 409")
    void packageHoldRefusedWhenItDoesNotFit() {
        PackagePlanner planner = mock(PackagePlanner.class);
        when(planner.load(5L, 50L)).thenReturn(java.util.Optional.of(new PackagePlanner.Def(50, 5, "Bridal", 6, 15, List.of(), 90)));
        when(planner.plan(any(), any(), any(), anyInt(), any(), anyBoolean())).thenReturn(java.util.Optional.empty());
        org.springframework.test.util.ReflectionTestUtils.setField(holds, "packagePlanner", planner);

        assertThatThrownBy(() -> holds.holdPackage(5, 50, 1, day, LocalTime.of(10, 0), "holder-1", false))
                .isInstanceOf(ResponseStatusException.class);
    }
}
