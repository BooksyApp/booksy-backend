package com.booksy.booking.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import com.booksy.booking.availability.SlotEngine.Reason;
import com.booksy.booking.model.Appointment;
import com.booksy.booking.repository.AppointmentRepository;
import com.booksy.catalog.api.ServiceCatalogApi;
import com.booksy.catalog.api.ServiceInfo;
import com.booksy.hours.api.BusinessDayHours;
import com.booksy.hours.api.BusinessHoursApi;
import com.booksy.staff.api.StaffDirectoryApi;
import com.booksy.staff.api.StaffInfo;
import com.booksy.staff.api.TimeSpan;
import com.booksy.timeoff.api.TimeOffApi;
import com.booksy.timeoff.api.TimeOffPeriod;

/**
 * The engine wired to real module data (mocked apis): the salon's step, its time zone, lead time, horizon,
 * each booking's own cleanup buffer, add-ons, and the create-path check ({@code explain}, what
 * {@code CustomerBookingService.requireOfferedSlot} calls) agreeing with the slot list.
 * Salon 5, Monday 2030-01-07, 09:00-18:00, staff 7; "now" is 10:00 in Baku (06:00 UTC).
 */
class AvailabilityExactnessTest {

    private static final LocalDate MON = LocalDate.of(2030, 1, 7);
    private final List<Appointment> booked = new ArrayList<>();
    private final Map<String, Object> policy = new HashMap<>();
    private BusinessHoursApi hours;
    private TimeOffApi timeOff;
    private StaffDirectoryApi staff;
    private JdbcTemplate jdbc;
    private AvailabilityCalculationService svc;

    @BeforeEach
    void setUp() {
        ServiceCatalogApi catalog = mock(ServiceCatalogApi.class);
        staff = mock(StaffDirectoryApi.class);
        hours = mock(BusinessHoursApi.class);
        timeOff = mock(TimeOffApi.class);
        AppointmentRepository appointments = mock(AppointmentRepository.class);
        jdbc = mock(JdbcTemplate.class);
        svc = new AvailabilityCalculationService(catalog, staff, hours, timeOff, appointments, jdbc);
        svc.clock = Clock.fixed(Instant.parse("2030-01-07T06:00:00Z"), ZoneOffset.UTC);

        policy.put("timezone", "Asia/Baku");
        policy.put("slot_interval_minutes", 20);
        policy.put("min_booking_notice_minutes", 0);
        policy.put("min_lead_time_minutes", 0);
        policy.put("max_booking_days_ahead", 30);
        policy.put("max_advance_days", 365);
        when(jdbc.queryForList(contains("slot_interval_minutes"), eq(5))).thenAnswer(i -> List.of(policy));

        // service 1: 60 min + 5 min cleanup; service 2: 30 min, no cleanup
        when(catalog.findService(1)).thenReturn(Optional.of(new ServiceInfo(1, 5L, "Cut", 60, 0, 0, 5, 0, 0)));
        when(catalog.findService(2)).thenReturn(Optional.of(new ServiceInfo(2, 5L, "Brows", 30, 0, 0, 0, 0, 0)));
        when(catalog.findService(1L)).thenReturn(Optional.of(new ServiceInfo(1, 5L, "Cut", 60, 0, 0, 5, 0, 0)));
        when(catalog.findService(2L)).thenReturn(Optional.of(new ServiceInfo(2, 5L, "Brows", 30, 0, 0, 0, 0, 0)));
        when(catalog.assignedStaffIds(anyLong())).thenReturn(List.of(7L));
        when(staff.findStaff(7L)).thenReturn(Optional.of(new StaffInfo(7L, 5L, "Aysel",
                Map.of(DayOfWeek.MONDAY, LocalTime.of(9, 0), DayOfWeek.TUESDAY, LocalTime.of(9, 0)),
                Map.of(DayOfWeek.MONDAY, LocalTime.of(18, 0), DayOfWeek.TUESDAY, LocalTime.of(18, 0)))));
        when(hours.hoursForDate(eq(5L), any())).thenReturn(new BusinessDayHours(5L, LocalTime.of(9, 0),
                LocalTime.of(18, 0), Set.of(DayOfWeek.MONDAY, DayOfWeek.TUESDAY)));
        when(timeOff.timeOffFor(anyLong(), any(), any())).thenReturn(List.of());
        when(appointments.findByBusinessIdAndAppointmentDate(anyLong(), any())).thenAnswer(i -> booked);
    }

    private List<String> slots(int service, LocalDate d, int extra) {
        return svc.calculateDailySlots(5, service, d, null, extra).getAvailableSlots();
    }

    private void book(int service, LocalDate d, String from, String to) {
        booked.add(new Appointment(100L + booked.size(), 5, 7, null, service, d,
                LocalTime.parse(from), LocalTime.parse(to), "CONFIRMED"));
    }

    @Test
    void salonStepAndTimezoneDecideTheGrid() {
        // 10:00 in Baku already: 09:00..09:40 are gone; 20-minute steps from opening; step echoed in the response
        List<String> today = slots(2, MON, 0);
        assertThat(today).startsWith("10:00", "10:20", "10:40").doesNotContain("09:40", "10:10");
        assertThat(svc.calculateDailySlots(5, 2, MON, null, 0).getSlotIntervalMinutes()).isEqualTo(20);
        assertThat(slots(2, MON.plusDays(1), 0)).startsWith("09:00", "09:20").endsWith("17:20");
    }

    @Test
    void leadTimeIsTheStricterOfTheTwoSettings() {
        policy.put("min_booking_notice_minutes", 30);
        policy.put("min_lead_time_minutes", 90);
        assertThat(slots(2, MON, 0).get(0)).isEqualTo("11:40");
        assertThat(svc.explain(5, 2, MON, null, 0, null, false, LocalTime.of(11, 20))).isEqualTo(Reason.BELOW_LEAD_TIME);
    }

    @Test
    void horizonIsTheShorterOfTheTwoSettings() {
        LocalDate far = MON.plusDays(36); // a Tuesday? any open day past 30 days
        while (far.getDayOfWeek() != DayOfWeek.MONDAY) far = far.plusDays(1);
        assertThat(slots(2, far, 0)).isEmpty();
        assertThat(svc.explain(5, 2, far, null, 0, null, false, LocalTime.of(10, 0))).isEqualTo(Reason.BEYOND_MAX_ADVANCE);
    }

    @Test
    void everyOfferedSlotIsAcceptedAndDisappearsOnceBooked() {
        LocalDate tue = MON.plusDays(1);
        for (int round = 0; round < 6; round++) {
            List<String> offered = slots(1, tue, 0);
            if (offered.isEmpty()) break;
            for (String s : offered) {
                assertThat(svc.explain(5, 1, tue, 7, 0, null, false, LocalTime.parse(s))).as(s).isEqualTo(Reason.OK);
            }
            String take = offered.get(offered.size() / 2);
            LocalTime st = LocalTime.parse(take);
            book(1, tue, take, st.plusMinutes(60).toString());
            assertThat(slots(1, tue, 0)).doesNotContain(take);
            assertThat(svc.explain(5, 1, tue, 7, 0, null, false, st)).isEqualTo(Reason.SLOT_TAKEN);
        }
    }

    @Test
    void anExistingBookingBlocksItsOwnCleanupBuffer() {
        LocalDate tue = MON.plusDays(1);
        policy.put("slot_interval_minutes", 5);
        book(1, tue, "10:00", "11:00");   // service 1 has 5 min cleanup -> staff busy until 11:05
        assertThat(slots(2, tue, 0)).contains("09:30", "11:05").doesNotContain("09:35", "11:00");
        assertThat(svc.explain(5, 2, tue, 7, 0, null, false, LocalTime.of(11, 0))).isEqualTo(Reason.SLOT_TAKEN);
        book(2, tue, "12:00", "12:30");   // no cleanup -> back to back
        assertThat(slots(2, tue, 0)).contains("11:30", "12:30");
    }

    @Test
    void addOnMinutesAreCountedOnBothSides() {
        LocalDate tue = MON.plusDays(1);
        // 30 + 25 add-on minutes: last 20-minute mark that ends by 18:00 is 17:00 (17:20 would end 18:15)
        assertThat(slots(2, tue, 25)).contains("17:00").doesNotContain("17:20");
        assertThat(svc.explain(5, 2, tue, 7, 25, null, false, LocalTime.of(17, 20))).isEqualTo(Reason.OUTSIDE_HOURS);
    }

    @Test
    void reasonsForClosedDayTimeOffAndOffGrid() {
        LocalDate wed = MON.plusDays(2);
        assertThat(svc.explain(5, 2, wed, 7, 0, null, false, LocalTime.of(10, 0))).isEqualTo(Reason.CLOSED_DAY);
        LocalDate tue = MON.plusDays(1);
        when(timeOff.timeOffFor(eq(7L), any(), any())).thenReturn(List.of(
                new TimeOffPeriod(7L, tue, tue, LocalTime.of(13, 0), LocalTime.of(14, 0), false)));
        assertThat(slots(2, tue, 0)).contains("12:20", "14:00").doesNotContain("12:40", "13:00", "13:40");
        assertThat(svc.explain(5, 2, tue, 7, 0, null, false, LocalTime.of(13, 0))).isEqualTo(Reason.TIME_OFF);
        assertThat(svc.explain(5, 2, tue, 7, 0, null, false, LocalTime.of(10, 10))).isEqualTo(Reason.OFF_GRID);
    }

    @Test
    void salonOpenUntilMidnightGetsItsLateSlotsAndTerminates() {
        LocalDate tue = MON.plusDays(1);
        when(hours.hoursForDate(eq(5L), any())).thenReturn(new BusinessDayHours(5L, LocalTime.of(9, 0),
                LocalTime.MIDNIGHT, Set.of(DayOfWeek.TUESDAY)));
        // staff works until 18:00 in this fixture: the salon's midnight close must not wrap or loop
        assertThat(slots(2, tue, 0)).endsWith("17:20");
    }

    private static TimeSpan span(String from, String to) {
        return new TimeSpan(LocalTime.parse(from), LocalTime.parse(to));
    }

    @Test
    void aShiftWrittenForTheDateReplacesTheWeeklyHoursSplitShiftIncluded() {
        LocalDate tue = MON.plusDays(1);
        // weekly 09:00-18:00, but Tuesday's rota says 10:00-12:00 and 14:00-16:00
        when(staff.shiftsOn(7L, tue)).thenReturn(List.of(span("10:00", "12:00"), span("14:00", "16:00")));
        List<String> s = slots(2, tue, 0);
        assertThat(s).startsWith("10:00").contains("11:20", "14:00", "15:20")
                .doesNotContain("09:00", "09:40", "11:40", "12:00", "13:40", "15:40", "16:00");
        assertThat(svc.explain(5, 2, tue, 7, 0, null, false, LocalTime.of(9, 0))).isEqualTo(Reason.OUTSIDE_HOURS);
        assertThat(svc.explain(5, 2, tue, 7, 0, null, false, LocalTime.of(12, 20))).isEqualTo(Reason.TIME_OFF);
        // a shift on a day the weekly hours have off makes the staff member bookable (Wednesday is closed
        // for the salon in this fixture, so open it)
        LocalDate thu = MON.plusDays(3);
        when(hours.hoursForDate(eq(5L), eq(thu))).thenReturn(new BusinessDayHours(5L, LocalTime.of(9, 0),
                LocalTime.of(18, 0), Set.of(DayOfWeek.THURSDAY)));
        assertThat(slots(2, thu, 0)).isEmpty();
        when(staff.shiftsOn(7L, thu)).thenReturn(List.of(span("12:00", "13:00")));
        assertThat(slots(2, thu, 0)).containsExactly("12:00", "12:20");
    }

    @Test
    void recurringBlocksLikeLunchTakeTimeOutOfTheListAndTheCheck() {
        LocalDate tue = MON.plusDays(1);
        when(staff.blocksOn(7L, tue)).thenReturn(List.of(span("13:00", "14:00")));
        assertThat(slots(2, tue, 0)).contains("12:20", "14:00").doesNotContain("12:40", "13:00", "13:40");
        assertThat(svc.explain(5, 2, tue, 7, 0, null, false, LocalTime.of(12, 40))).isEqualTo(Reason.TIME_OFF);
    }

    @Test
    void cancelledNoShowAndCompletedReleaseTheirTimePendingHoldsIt() {
        LocalDate tue = MON.plusDays(1);
        booked.add(new Appointment(200L, 5, 7, null, 2, tue, LocalTime.of(10, 0), LocalTime.of(10, 30), "NO_SHOW"));
        booked.add(new Appointment(201L, 5, 7, null, 2, tue, LocalTime.of(11, 0), LocalTime.of(11, 30), "CANCELLED"));
        booked.add(new Appointment(202L, 5, 7, null, 2, tue, LocalTime.of(12, 0), LocalTime.of(12, 30), "PENDING"));
        booked.add(new Appointment(203L, 5, 7, null, 2, tue, LocalTime.of(13, 0), LocalTime.of(13, 30), "COMPLETED"));
        assertThat(slots(2, tue, 0)).contains("10:00", "11:00", "13:00").doesNotContain("12:00");
        assertThat(svc.explain(5, 2, tue, 7, 0, null, false, LocalTime.of(12, 0))).isEqualTo(Reason.SLOT_TAKEN);
        assertThat(AvailabilityCalculationService.releasesTime("no_show")).isTrue();
        assertThat(AvailabilityCalculationService.releasesTime("COMPLETED")).isTrue();
        assertThat(AvailabilityCalculationService.releasesTime("CONFIRMED")).isFalse();
    }

    @Test
    void aVisitThatWouldEndAtMidnightIsNotOfferedBecauseItCannotBeStored() {
        LocalDate tue = MON.plusDays(1);
        when(hours.hoursForDate(eq(5L), any())).thenReturn(new BusinessDayHours(5L, LocalTime.of(9, 0),
                LocalTime.MIDNIGHT, Set.of(DayOfWeek.TUESDAY)));
        when(staff.shiftsOn(7L, tue)).thenReturn(List.of(span("20:00", "00:00")));
        // 30-minute service: 23:20 would end 23:50 (fine); 23:40 would end 00:10 (next day)
        assertThat(slots(2, tue, 0)).endsWith("23:20");
        // 60-minute service: 23:00 would end exactly at 24:00, which LocalTime cannot store (create 422'd it)
        assertThat(slots(1, tue, 0)).endsWith("22:40").doesNotContain("23:00");
        assertThat(svc.explain(5, 1, tue, 7, 0, null, false, LocalTime.of(23, 0))).isEqualTo(Reason.OUTSIDE_HOURS);
    }

    @Test
    void addOnIdsAreSummedLikeTheBooking() {
        when(jdbc.queryForList(contains("FROM addons"), eq(Integer.class), eq(11L), eq(5))).thenReturn(List.of(15));
        when(jdbc.queryForList(contains("FROM addons"), eq(Integer.class), eq(12L), eq(5))).thenReturn(List.of(10));
        when(jdbc.queryForList(contains("FROM addons"), eq(Integer.class), eq(99L), eq(5))).thenReturn(List.of());
        assertThat(svc.addonMinutes(5, List.of(11L, 12L, 99L))).isEqualTo(25);
        assertThat(svc.addonMinutes(5, List.of())).isZero();
        LocalDate tue = MON.plusDays(1);
        assertThat(slots(2, tue, svc.addonMinutes(5, List.of(11L, 12L)))).contains("17:00").doesNotContain("17:20");
    }
}
