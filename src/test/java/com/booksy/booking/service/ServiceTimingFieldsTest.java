package com.booksy.booking.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import com.booksy.booking.availability.SlotEngine;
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
 * salon-hub service / combo form fields that must change the offered times: a service's own booking interval,
 * and a combo's "time between services". Run against the real calculator, only module apis mocked.
 *
 * <p>Salon 5, Monday 09:00-17:00, salon step 15. Service 1 "Hair" 60 min (staff 7), service 2 "Nails" 30 min
 * (staff 8), service 4 "Massage" 30 min with a 45-minute booking interval (staff 7).
 */
class ServiceTimingFieldsTest {

    private AvailabilityCalculationService calc;
    private BasketPlanner basket;
    private final List<Appointment> booked = new ArrayList<>();
    private final LocalDate day = nextMonday();
    private final Map<Long, Integer> mins = Map.of(1L, 60, 2L, 30, 4L, 30);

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
        AppointmentRepository appointments = mock(AppointmentRepository.class);
        calc = new AvailabilityCalculationService(catalog, staff, hours, timeOff, appointments, mock(JdbcTemplate.class));
        basket = new BasketPlanner(calc);
        when(catalog.findService(1)).thenReturn(Optional.of(new ServiceInfo(1, 5L, "Hair", 60, 0, 0, 0, 0, 0)));
        when(catalog.findService(2)).thenReturn(Optional.of(new ServiceInfo(2, 5L, "Nails", 30, 0, 0, 0, 0, 0)));
        when(catalog.findService(4)).thenReturn(Optional.of(new ServiceInfo(4, 5L, "Massage", 30, 45, 0, 0, 0, 0)));
        when(catalog.assignedStaffIds(1)).thenReturn(List.of(7L));
        when(catalog.assignedStaffIds(2)).thenReturn(List.of(8L));
        when(catalog.assignedStaffIds(4)).thenReturn(List.of(7L));
        for (long id : new long[] {7, 8}) {
            when(staff.findStaff(id)).thenReturn(Optional.of(new StaffInfo(id, 10L, "S" + id,
                    Map.of(DayOfWeek.MONDAY, LocalTime.of(9, 0)), Map.of(DayOfWeek.MONDAY, LocalTime.of(17, 0)))));
        }
        when(hours.hoursForDate(eq(5L), any())).thenReturn(new BusinessDayHours(
                5L, LocalTime.of(9, 0), LocalTime.of(17, 0), Set.of(DayOfWeek.MONDAY)));
        when(timeOff.timeOffFor(anyLong(), any(), any())).thenReturn(List.of());
        when(appointments.findByBusinessIdAndAppointmentDate(anyLong(), any())).thenAnswer(i -> booked);
    }

    private Ctx ctx(boolean parallel) {
        return new Ctx(5, day, null, false, parallel, ids -> ids, (s, st) -> mins.get(s), Set.of());
    }

    // ── service booking interval ──────────────────────────────────────────

    @Test
    @DisplayName("No booking interval: the salon's 15-minute step")
    void noIntervalKeepsTheSalonStep() {
        assertThat(calc.calculateDailySlots(5, 1, day, null).getAvailableSlots())
                .startsWith("09:00", "09:15", "09:30");
    }

    @Test
    @DisplayName("A 45-minute booking interval offers 09:00, 09:45, 10:30 ... and the create path agrees")
    void bookingIntervalSetsTheStartStep() {
        var slots = calc.calculateDailySlots(5, 4, day, null);
        assertThat(slots.getAvailableSlots()).startsWith("09:00", "09:45", "10:30").doesNotContain("09:15");
        assertThat(slots.getSlotIntervalMinutes()).isEqualTo(45);
        assertThat(calc.explain(5, 4, day, null, 0, null, false, LocalTime.of(9, 15)))
                .isEqualTo(SlotEngine.Reason.OFF_GRID);
        assertThat(calc.explain(5, 4, day, null, 0, null, false, LocalTime.of(9, 45)))
                .isEqualTo(SlotEngine.Reason.OK);
    }

    @Test
    @DisplayName("A basket starting with that service uses its interval too")
    void basketUsesTheFirstServicesInterval() {
        List<Plan> plans = basket.plans(ctx(false), List.of(new Item(4, 7L), new Item(2, 8L)), 15);
        assertThat(plans).extracting(Plan::start).contains(LocalTime.of(9, 45)).doesNotContain(LocalTime.of(9, 15));
        assertThat(basket.plan(ctx(false), List.of(new Item(4, 7L)), LocalTime.of(9, 15))).isEmpty();
    }

    // ── combo time between services ───────────────────────────────────────

    @Test
    @DisplayName("Without a gap the next combo step starts when the previous ends")
    void noGapBackToBack() {
        Plan p = basket.plan(ctx(false), List.of(new Item(1, 7L), new Item(2, 8L)), LocalTime.of(9, 0)).orElseThrow();
        assertThat(p.segments().get(1).start()).isEqualTo(LocalTime.of(10, 0));
        assertThat(p.end()).isEqualTo(LocalTime.of(10, 30));
    }

    @Test
    @DisplayName("A 20-minute gap shifts the next step and lengthens the visit")
    void gapShiftsTheNextStep() {
        Plan p = basket.plan(ctx(false), List.of(new Item(1, 7L), new Item(2, 8L, false, 20)), LocalTime.of(9, 0))
                .orElseThrow();
        assertThat(p.segments().get(1).start()).isEqualTo(LocalTime.of(10, 20));
        assertThat(p.end()).isEqualTo(LocalTime.of(10, 50));
    }

    @Test
    @DisplayName("A step with a gap is never run in parallel, even when the salon allows parallel work")
    void gapNeverParallel() {
        // Nails master busy 10:20-11:10: after Hair + 20 minutes (and the tolerated 5/10 more) there is no room.
        booked.add(new Appointment(100L, 5, 8, null, 2, day, LocalTime.of(10, 20), LocalTime.of(11, 10), "CONFIRMED"));
        assertThat(basket.plan(ctx(true), List.of(new Item(1, 7L), new Item(2, 8L)), LocalTime.of(9, 0)))
                .get().extracting(Plan::parallel).isEqualTo(true);   // without a gap: the parallel fallback
        assertThat(basket.plan(ctx(true), List.of(new Item(1, 7L), new Item(2, 8L, false, 20)), LocalTime.of(9, 0)))
                .isEmpty();
    }

    @Test
    @DisplayName("Package steps: the gap moves the next step's offset and the package's total length")
    void packageOffsetsIncludeTheGap() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForList(anyString(), any(Object[].class))).thenAnswer(inv -> {
            String sql = inv.getArgument(0);
            if (sql.contains("FROM visit_packages p")) {
                Map<String, Object> h = new HashMap<>();
                h.put("max_party_size", 1);
                h.put("name", "Combo");
                h.put("booking_interval", 0);
                h.put("active", true);
                return List.of(h);
            }
            return List.of(row(0, 1, 60, 25), row(1, 2, 30, 0));
        });
        PackagePlanner.Def def = new PackagePlanner(jdbc, calc).load(5, 50).orElseThrow();
        assertThat(def.steps().get(1).offset()).isEqualTo(85);
        assertThat(def.steps().get(1).gapBefore()).isEqualTo(25);
        assertThat(def.totalMinutes()).isEqualTo(115);
    }

    private static Map<String, Object> row(int pos, long service, int minutes, int gap) {
        Map<String, Object> r = new HashMap<>();
        r.put("position", pos);
        r.put("step_service_id", service);
        r.put("staff_id", null);
        r.put("parallel", false);
        r.put("gap_after_minutes", gap);
        r.put("name", "s" + service);
        r.put("duration", minutes);
        r.put("price", BigDecimal.TEN);
        return r;
    }
}
