package com.booksy.booking.availability;

import static com.booksy.booking.availability.SlotEngine.Reason.*;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.booksy.booking.availability.SlotEngine.Busy;
import com.booksy.booking.availability.SlotEngine.ChainOracle;
import com.booksy.booking.availability.SlotEngine.Grid;
import com.booksy.booking.availability.SlotEngine.Need;
import com.booksy.booking.availability.SlotEngine.Placement;
import com.booksy.booking.availability.SlotEngine.Span;
import com.booksy.booking.availability.SlotEngine.StaffDay;

/** The exactness proof of the availability engine as a pure function (docs/availability-algorithm.md). */
class SlotEngineTest {

    private static final int OPEN = 9 * 60;
    private static final int CLOSE = 18 * 60;
    private static final int ANY = Integer.MIN_VALUE; // no lead-time restriction on this day

    private static int t(String hhmm) {
        return SlotEngine.parseHhmm(hhmm);
    }

    private static List<String> fmt(List<Integer> starts) {
        return starts.stream().map(SlotEngine::hhmm).toList();
    }

    private static StaffDay day(List<Span> blocked, List<Busy> busy) {
        return new StaffDay(1, new Span(OPEN, CLOSE), blocked, busy);
    }

    private static StaffDay open() {
        return day(List.of(), List.of());
    }

    private static Grid grid(int step) {
        return new Grid(step, OPEN);
    }

    // ── grid ────────────────────────────────────────────────────────────────

    @ParameterizedTest(name = "step {0}: every start is on the grid counted from opening")
    @ValueSource(ints = {5, 10, 15, 20, 25, 30})
    void gridAlignmentForEveryAllowedStep(int step) {
        List<Integer> starts = SlotEngine.starts(open(), Need.of(30, 0), grid(step), ANY);
        assertThat(starts.get(0)).isEqualTo(OPEN);
        for (int i = 0; i < starts.size(); i++) {
            assertThat(starts.get(i)).isEqualTo(OPEN + i * step);
            assertThat((starts.get(i) - OPEN) % step).isZero();
        }
        // the last start ends the 30-minute service exactly at closing or earlier
        int last = starts.get(starts.size() - 1);
        assertThat(last + 30).isLessThanOrEqualTo(CLOSE);
        assertThat(last + step + 30).isGreaterThan(CLOSE);
        assertThat(starts).hasSize((CLOSE - 30 - OPEN) / step + 1);
    }

    @Test
    void step25FromOpeningGivesTheSalonsOwnMarks() {
        assertThat(fmt(SlotEngine.starts(open(), Need.of(30, 0), grid(25), ANY)))
                .startsWith("09:00", "09:25", "09:50", "10:15", "10:40", "11:05");
    }

    @Test
    void openingOffTheHourAnchorsTheGrid() {
        StaffDay d = new StaffDay(1, new Span(t("09:10"), CLOSE), List.of(), List.of());
        assertThat(fmt(SlotEngine.starts(d, Need.of(30, 0), new Grid(15, t("09:10")), ANY)))
                .startsWith("09:10", "09:25", "09:40");
    }

    @Test
    void staffStartingLaterThanOpeningStaysOnTheSalonGrid() {
        StaffDay d = new StaffDay(1, new Span(t("09:10"), CLOSE), List.of(), List.of());
        assertThat(fmt(SlotEngine.starts(d, Need.of(30, 0), grid(15), ANY))).startsWith("09:15", "09:30");
        assertThat(SlotEngine.check(d, Need.of(30, 0), t("09:10"), ANY, grid(15))).isEqualTo(OFF_GRID);
    }

    @Test
    void durationNotAMultipleOfTheStep() {
        // 37-minute service, step 15: last start must end by 18:00 -> 17:15 (ends 17:52); 17:30 would end 18:07
        List<String> s = fmt(SlotEngine.starts(open(), Need.of(37, 0), grid(15), ANY));
        assertThat(s).contains("17:15").doesNotContain("17:30");
        // booking at 10:00 for 37 min frees the staff at 10:37 -> next grid start 10:45, not 10:30
        StaffDay d = day(List.of(), List.of(Need.of(37, 0).occupied(t("10:00"))));
        List<String> after = fmt(SlotEngine.starts(d, Need.of(37, 0), grid(15), ANY));
        assertThat(after).contains("09:15", "10:45").doesNotContain("09:30", "09:45", "10:00", "10:15", "10:30");
        // with step 5 the next start is 10:40 (first grid mark >= 10:37)
        assertThat(fmt(SlotEngine.starts(d, Need.of(37, 0), grid(5), ANY))).contains("10:40").doesNotContain("10:35");
    }

    // ── buffers / back-to-back ──────────────────────────────────────────────

    @Test
    @DisplayName("service ends 11:00, buffer 0 -> next start 11:00 is allowed")
    void backToBackWithoutBuffer() {
        StaffDay d = day(List.of(), List.of(Need.of(60, 0).occupied(t("10:00"))));
        assertThat(SlotEngine.check(d, Need.of(30, 0), t("11:00"), ANY, grid(5))).isEqualTo(OK);
        assertThat(SlotEngine.check(d, Need.of(30, 0), t("10:55"), ANY, grid(5))).isEqualTo(SLOT_TAKEN);
        // and the earlier side: a 60-min service may end exactly when the booking starts
        assertThat(SlotEngine.check(d, Need.of(60, 0), t("09:00"), ANY, grid(5))).isEqualTo(OK);
        assertThat(SlotEngine.check(d, Need.of(60, 0), t("09:05"), ANY, grid(5))).isEqualTo(SLOT_TAKEN);
    }

    @Test
    @DisplayName("booking 10:00-11:00 with 5-min cleanup -> next start 11:05, 11:00 blocked")
    void existingBookingsBufferBlocksUntilItEnds() {
        StaffDay d = day(List.of(), List.of(Need.of(60, 5).occupied(t("10:00"))));
        assertThat(SlotEngine.check(d, Need.of(30, 0), t("11:00"), ANY, grid(5))).isEqualTo(SLOT_TAKEN);
        assertThat(SlotEngine.check(d, Need.of(30, 0), t("11:05"), ANY, grid(5))).isEqualTo(OK);
        assertThat(fmt(SlotEngine.starts(d, Need.of(30, 0), grid(5), ANY))).contains("09:30", "11:05")
                .doesNotContain("09:35", "10:00", "11:00");
    }

    @Test
    @DisplayName("the candidate's own cleanup must not run into the next booking")
    void candidatesOwnBufferBlocksBeforeTheNextBooking() {
        StaffDay d = day(List.of(), List.of(Need.of(60, 0).occupied(t("11:00"))));
        // 60-min service + 10 cleanup at 10:00 would occupy until 11:10 -> refused; 09:50 fits exactly
        assertThat(SlotEngine.check(d, Need.of(60, 10), t("10:00"), ANY, grid(5))).isEqualTo(SLOT_TAKEN);
        assertThat(SlotEngine.check(d, Need.of(60, 10), t("09:50"), ANY, grid(5))).isEqualTo(OK);
    }

    @Test
    void paddingBeforeIsHonouredBothWays() {
        Need withPad = new Need(10, 30, 0, 0, 1);
        StaffDay d = day(List.of(), List.of(Need.of(60, 0).occupied(t("10:00"))));
        assertThat(SlotEngine.check(d, withPad, t("11:00"), ANY, grid(5))).isEqualTo(SLOT_TAKEN);
        assertThat(SlotEngine.check(d, withPad, t("11:10"), ANY, grid(5))).isEqualTo(OK);
    }

    @Test
    void addOnsExtendTheServiceMinutes() {
        // base 45 + add-ons 15 + 5 = 65 minutes: last start before 18:00 on a 5-min grid is 16:55
        Need n = Need.of(45 + 15 + 5, 0);
        List<String> s = fmt(SlotEngine.starts(open(), n, grid(5), ANY));
        assertThat(s).contains("16:55").doesNotContain("17:00");
        StaffDay d = day(List.of(), List.of(n.occupied(t("10:00"))));
        assertThat(SlotEngine.check(d, Need.of(30, 0), t("11:00"), ANY, grid(5))).isEqualTo(SLOT_TAKEN);
        assertThat(SlotEngine.check(d, Need.of(30, 0), t("11:05"), ANY, grid(5))).isEqualTo(OK);
    }

    // ── end of day / midnight ───────────────────────────────────────────────

    @Test
    @DisplayName("last start: ending exactly at closing is valid, one minute later is not")
    void lastStartOfTheDay() {
        assertThat(SlotEngine.check(open(), Need.of(60, 0), t("17:00"), ANY, null)).isEqualTo(OK);
        assertThat(SlotEngine.check(open(), Need.of(60, 0), t("17:01"), ANY, null)).isEqualTo(OUTSIDE_HOURS);
        assertThat(SlotEngine.check(open(), Need.of(60, 0), t("08:59"), ANY, null)).isEqualTo(OUTSIDE_HOURS);
    }

    @Test
    @DisplayName("the cleanup buffer may run past closing (documented); the service may not")
    void bufferMayRunPastClosing() {
        assertThat(SlotEngine.check(open(), Need.of(60, 15), t("17:00"), ANY, grid(15))).isEqualTo(OK);
        assertThat(fmt(SlotEngine.starts(open(), Need.of(60, 15), grid(15), ANY))).endsWith("17:00");
    }

    @Test
    void processingTimeCountsForHoursButLeavesTheStaffFree() {
        Need colour = new Need(0, 30, 30, 0, 1); // 30 applying, 30 developing (staff free)
        assertThat(SlotEngine.check(open(), colour, t("17:00"), ANY, null)).isEqualTo(OK);
        assertThat(SlotEngine.check(open(), colour, t("17:05"), ANY, null)).isEqualTo(OUTSIDE_HOURS);
        StaffDay d = day(List.of(), List.of(colour.occupied(t("10:00"))));
        assertThat(SlotEngine.check(d, Need.of(30, 0), t("10:30"), ANY, null)).isEqualTo(OK);
    }

    @Test
    void salonClosingAtMidnight() {
        assertThat(SlotEngine.endMinute(LocalTime.MIDNIGHT)).isEqualTo(1440);
        assertThat(SlotEngine.endMinute(LocalTime.MAX)).isEqualTo(1440);
        StaffDay late = new StaffDay(1, new Span(t("18:00"), 1440), List.of(), List.of());
        List<String> s = fmt(SlotEngine.starts(late, Need.of(60, 10), new Grid(30, t("18:00")), ANY));
        assertThat(s).endsWith("23:00").doesNotContain("23:30");
        assertThat(s).hasSize(11); // 18:00..23:00 every 30 minutes, terminates (no wrap-around)
    }

    // ── breaks / time-off ───────────────────────────────────────────────────

    @Test
    void partialTimeOffOverlapsAreBlockedOnBothEdges() {
        StaffDay d = day(List.of(new Span(t("13:00"), t("14:00"))), List.of());
        Need n = Need.of(30, 5);
        assertThat(SlotEngine.check(d, n, t("12:25"), ANY, null)).isEqualTo(OK);        // 12:25-12:55 + 5 = 13:00
        assertThat(SlotEngine.check(d, n, t("12:30"), ANY, null)).isEqualTo(TIME_OFF);  // buffer would hit the break
        assertThat(SlotEngine.check(d, n, t("13:45"), ANY, null)).isEqualTo(TIME_OFF);
        assertThat(SlotEngine.check(d, n, t("14:00"), ANY, null)).isEqualTo(OK);
        assertThat(fmt(SlotEngine.starts(d, n, grid(15), ANY))).contains("12:15", "14:00")
                .doesNotContain("12:30", "12:45", "13:00", "13:30");
    }

    @Test
    void fullDayTimeOffEmptiesTheDay() {
        StaffDay d = day(List.of(new Span(0, 1440)), List.of());
        assertThat(SlotEngine.starts(d, Need.of(30, 0), grid(15), ANY)).isEmpty();
    }

    @Test
    void notWorkingIsReported() {
        StaffDay off = new StaffDay(1, null, List.of(), List.of());
        assertThat(SlotEngine.check(off, Need.of(30, 0), t("10:00"), ANY, null)).isEqualTo(STAFF_NOT_WORKING);
        assertThat(SlotEngine.starts(off, Need.of(30, 0), grid(15), ANY)).isEmpty();
    }

    @Test
    void freeWindowsAreWorkMinusBlockedMinusBusy() {
        StaffDay d = day(List.of(new Span(t("13:00"), t("14:00"))), List.of(Need.of(60, 5).occupied(t("10:00"))));
        assertThat(SlotEngine.freeWindows(d)).containsExactly(
                new Span(OPEN, t("10:00")), new Span(t("11:05"), t("13:00")), new Span(t("14:00"), CLOSE));
    }

    // ── lead time ───────────────────────────────────────────────────────────

    @Test
    void leadTimeCutsTheMorning() {
        List<String> s = fmt(SlotEngine.starts(open(), Need.of(30, 0), grid(15), t("11:07")));
        assertThat(s.get(0)).isEqualTo("11:15");
        assertThat(SlotEngine.check(open(), Need.of(30, 0), t("11:00"), t("11:07"), grid(15))).isEqualTo(BELOW_LEAD_TIME);
        assertThat(SlotEngine.starts(open(), Need.of(30, 0), grid(15), 1440)).isEmpty();
    }

    // ── parallel clients ────────────────────────────────────────────────────

    @Test
    void parallelClientsUpToTheLimit() {
        Need two = new Need(0, 30, 0, 0, 2);
        StaffDay one = day(List.of(), List.of(new Busy(t("10:00"), t("10:30"), true)));
        assertThat(SlotEngine.check(one, two, t("10:00"), ANY, null)).isEqualTo(OK);
        StaffDay full = day(List.of(), List.of(new Busy(t("10:00"), t("10:30"), true), new Busy(t("10:00"), t("10:30"), true)));
        assertThat(SlotEngine.check(full, two, t("10:00"), ANY, null)).isEqualTo(SLOT_TAKEN);
        StaffDay strict = day(List.of(), List.of(Busy.strict(t("10:00"), t("10:30"))));
        assertThat(SlotEngine.check(strict, two, t("10:00"), ANY, null)).isEqualTo(SLOT_TAKEN);
    }

    // ── any staff ───────────────────────────────────────────────────────────

    @Test
    void anyStaffIsTheUnionOfEachStaffMembersStarts() {
        StaffDay a = new StaffDay(1, new Span(OPEN, CLOSE), List.of(), List.of(Need.of(60, 0).occupied(t("10:00"))));
        StaffDay b = new StaffDay(2, new Span(OPEN, CLOSE), List.of(), List.of(Need.of(60, 0).occupied(t("10:30"))));
        var any = SlotEngine.startsAny(List.of(a, b), Map.of(1L, Need.of(30, 0), 2L, Need.of(30, 0)), grid(15), ANY);
        assertThat(any).contains(t("10:00"), t("11:00"), t("11:30")).doesNotContain(t("10:30"));
        StaffDay c = new StaffDay(2, new Span(OPEN, CLOSE), List.of(), List.of(Need.of(60, 0).occupied(t("10:00"))));
        var none = SlotEngine.startsAny(List.of(a, c), Map.of(1L, Need.of(30, 0), 2L, Need.of(30, 0)), grid(15), ANY);
        assertThat(none).doesNotContain(t("10:00"), t("10:15"), t("10:30"));
    }

    // ── chains ──────────────────────────────────────────────────────────────

    /** A small in-memory salon for chain tests: staff days, per-step needs and candidate order. */
    private record Salon(Map<Long, StaffDay> days, List<Map<Long, Need>> steps, List<List<Long>> order)
            implements SlotEngine.ChainOracle {
        public List<Long> candidates(int step, long prev) {
            List<Long> c = new ArrayList<>(order.get(step));
            if (c.remove(Long.valueOf(prev))) c.add(0, prev);
            return c;
        }

        public int minutes(int step, long staff) {
            Need n = steps.get(step).get(staff);
            return n.serviceMinutes() + n.processingMinutes();
        }

        public int bufferAfter(int step) {
            return steps.get(step).values().iterator().next().bufferAfter();
        }

        public boolean free(int step, long staff, int start) {
            return SlotEngine.check(days.get(staff), steps.get(step).get(staff), start, ANY, null) == OK;
        }
    }

    private static StaffDay staff(long id, Busy... busy) {
        return new StaffDay(id, new Span(OPEN, CLOSE), List.of(), List.of(busy));
    }

    @Test
    void chainWithDifferentStaffRunsBackToBack() {
        // haircut 60 (+10 cleanup) by 1, then nails 30 by 2: nails start when the client leaves (11:00), not 11:10
        Salon s = new Salon(Map.of(1L, staff(1), 2L, staff(2)),
                List.of(Map.of(1L, Need.of(60, 10)), Map.of(2L, Need.of(30, 0))), List.of(List.of(1L), List.of(2L)));
        List<Placement> p = SlotEngine.chain(2, t("10:00"), false, new int[] {0}, 1000, s).orElseThrow();
        assertThat(p).containsExactly(new Placement(0, 1, t("10:00"), t("11:00")), new Placement(1, 2, t("11:00"), t("11:30")));
    }

    @Test
    void chainWithTheSameStaffWaitsForTheirCleanup() {
        Salon s = new Salon(Map.of(1L, staff(1)),
                List.of(Map.of(1L, Need.of(60, 10)), Map.of(1L, Need.of(30, 0))), List.of(List.of(1L), List.of(1L)));
        List<Placement> p = SlotEngine.chain(2, t("10:00"), false, new int[] {0}, 1000, s).orElseThrow();
        assertThat(p.get(1).start()).isEqualTo(t("11:10"));
    }

    @Test
    void chainFailsWhenAnyStepDoesNotFitAndAnyStaffResolvesInOrder() {
        // step 2 can be done by 2 or 3; 2 is busy 11:00-11:30, so 3 gets it (deterministic: first free in order)
        Salon s = new Salon(Map.of(1L, staff(1), 2L, staff(2, Busy.strict(t("11:00"), t("11:30"))), 3L, staff(3)),
                List.of(Map.of(1L, Need.of(60, 0)), Map.of(2L, Need.of(30, 0), 3L, Need.of(30, 0))),
                List.of(List.of(1L), List.of(2L, 3L)));
        assertThat(SlotEngine.chain(2, t("10:00"), false, new int[] {0}, 1000, s).orElseThrow().get(1).staffId()).isEqualTo(3L);
        Salon only2 = new Salon(s.days(), List.of(Map.of(1L, Need.of(60, 0)), Map.of(2L, Need.of(30, 0))),
                List.of(List.of(1L), List.of(2L)));
        assertThat(SlotEngine.chain(2, t("10:00"), false, new int[] {0}, 1000, only2)).isEmpty();
        // the last step must end by closing too
        assertThat(SlotEngine.chain(2, t("17:00"), false, new int[] {0}, 1000, s)).isEmpty();
        assertThat(SlotEngine.chain(2, t("16:30"), false, new int[] {0}, 1000, s)).isPresent();
    }

    @Test
    void parallelIsOnlyAFallbackWhenBackToBackDoesNotFit() {
        Salon s = new Salon(Map.of(1L, staff(1), 2L, staff(2)),
                List.of(Map.of(1L, Need.of(60, 0)), Map.of(2L, Need.of(30, 0))), List.of(List.of(1L), List.of(2L)));
        // back to back fits at 10:00, so the visit is the customer's order even though parallel is allowed
        assertThat(SlotEngine.chain(2, t("10:00"), true, new int[] {0}, 1000, s).orElseThrow().get(1).start()).isEqualTo(t("11:00"));
        // 17:00: back to back would end 18:30 (closing 18:00); only together does it fit, and only when allowed
        assertThat(SlotEngine.chain(2, t("17:00"), true, new int[] {0}, 1000, s).orElseThrow().get(1).start()).isEqualTo(t("17:00"));
        assertThat(SlotEngine.chain(2, t("17:00"), false, new int[] {0}, 1000, s)).isEmpty();
    }

    @Test
    void servicesThatMayNotOverlapAreNeverRunTogether() {
        Salon base = new Salon(Map.of(1L, staff(1), 2L, staff(2)),
                List.of(Map.of(1L, Need.of(60, 0)), Map.of(2L, Need.of(30, 0))), List.of(List.of(1L), List.of(2L)));
        ChainOracle sameBodyPart = new ChainOracle() {
            public List<Long> candidates(int step, long prev) { return base.candidates(step, prev); }
            public int minutes(int step, long staff) { return base.minutes(step, staff); }
            public int bufferAfter(int step) { return base.bufferAfter(step); }
            public boolean free(int step, long staff, int start) { return base.free(step, staff, start); }
            public boolean mayOverlap(int earlier, int later) { return false; }
        };
        assertThat(SlotEngine.chain(2, t("17:00"), true, new int[] {0}, 1000, sameBodyPart)).isEmpty();
    }

    @Test
    void afterAParallelPairTheNextStepWaitsForTheClientToBeFree() {
        // 1: 60 min by A, 2: 30 min by B together with it (forced: B is busy from 10:30), 3: 15 min by C.
        // Step 3 may not start at 10:30 while the client is still in step 1 until 11:00.
        Salon s = new Salon(Map.of(1L, staff(1, Busy.strict(t("11:00"), t("18:00"))), 2L, staff(2, Busy.strict(t("10:30"), t("18:00"))), 3L, staff(3)),
                List.of(Map.of(1L, Need.of(60, 0)), Map.of(2L, Need.of(30, 0)), Map.of(3L, Need.of(15, 0))),
                List.of(List.of(1L), List.of(2L), List.of(3L)));
        List<Placement> p = SlotEngine.chain(3, t("10:00"), true, new int[] {0}, 1000, s).orElseThrow();
        assertThat(p.get(1).start()).isEqualTo(t("10:00"));
        assertThat(p.get(2).start()).isEqualTo(t("11:00"));
    }

    @Test
    void backtrackingFindsTheAssignmentAGreedyFirstChoiceWouldMiss() {
        // Step 1 by A (preferred) or B; step 2 only by A. A has a 15-minute cleanup after step 1 and a booking at
        // 11:30, so A doing step 1 leaves step 2 no room (11:15-11:45). B doing step 1 lets A do step 2 at 11:00.
        Salon s = new Salon(Map.of(1L, staff(1, Busy.strict(t("11:30"), t("12:00"))), 2L, staff(2)),
                List.of(Map.of(1L, Need.of(60, 15), 2L, Need.of(60, 15)), Map.of(1L, Need.of(30, 0))),
                List.of(List.of(1L, 2L), List.of(1L)));
        List<Placement> p = SlotEngine.chain(2, t("10:00"), false, new int[] {0, 5, 10}, 1000, s).orElseThrow();
        assertThat(p).containsExactly(new Placement(0, 2, t("10:00"), t("11:00")), new Placement(1, 1, t("11:00"), t("11:30")));
    }

    @Test
    void theSameMasterKeepsGoingAfterTheirCleanupRatherThanSwitching() {
        // step 2 by 1 or 2; 1 did step 1 (cleanup 10): fewest changes of master beats starting 10 minutes earlier
        Salon s = new Salon(Map.of(1L, staff(1), 2L, staff(2)),
                List.of(Map.of(1L, Need.of(60, 10)), Map.of(1L, Need.of(30, 0), 2L, Need.of(30, 0))),
                List.of(List.of(1L), List.of(2L, 1L)));
        List<Placement> p = SlotEngine.chain(2, t("10:00"), false, new int[] {0, 5, 10}, 1000, s).orElseThrow();
        assertThat(p.get(1)).isEqualTo(new Placement(1, 1, t("11:10"), t("11:40")));
    }

    @Test
    void conversions() {
        assertThat(SlotEngine.endMinute(LocalTime.of(10, 30, 20))).isEqualTo(631);
        assertThat(SlotEngine.startMinute(LocalTime.of(10, 30, 20))).isEqualTo(630);
        assertThat(SlotEngine.normaliseStep(7)).isEqualTo(15);
        assertThat(SlotEngine.normaliseStep(25)).isEqualTo(25);
        assertThat(SlotEngine.normaliseStep(null)).isEqualTo(15);
        assertThat(new Grid(25, OPEN).firstAtOrAfter(OPEN + 1)).isEqualTo(OPEN + 25);
        assertThat(Optional.of(SlotEngine.hhmm(t("07:05")))).contains("07:05");
    }
}
