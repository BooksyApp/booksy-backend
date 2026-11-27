package com.booksy.booking.availability;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import org.junit.jupiter.api.Test;

import com.booksy.booking.availability.SlotEngine.Busy;
import com.booksy.booking.availability.SlotEngine.Grid;
import com.booksy.booking.availability.SlotEngine.Need;
import com.booksy.booking.availability.SlotEngine.Span;
import com.booksy.booking.availability.SlotEngine.StaffDay;

/**
 * Seeded randomized check of the engine against an independent, deliberately naive oracle (a boolean per
 * minute). For thousands of random days it asserts: every returned start is on the grid; no returned start
 * overlaps an occupied or blocked minute; the list is exactly the set of starts the oracle accepts; booking any
 * returned start is accepted by the create-path check ({@link SlotEngine#check}) and that start then disappears;
 * and a whole day booked greedily never produces an overlap.
 */
class SlotEnginePropertyTest {

    private static final long SEED = 20261127L;

    /** Minute-mask oracle: valid iff on grid, after earliest, client time in hours, occupied minutes all free. */
    private static boolean oracle(boolean[] taken, Span work, Need n, Grid g, int earliest, int s) {
        if (!g.on(s) || s < earliest || work == null) return false;
        if (s < work.start() || s + n.serviceMinutes() + n.processingMinutes() > work.end()) return false;
        for (int m = s - n.padBefore(); m < s + n.serviceMinutes() + n.bufferAfter(); m++) {
            if (m >= 0 && m < taken.length && taken[m]) return false;
        }
        return true;
    }

    private static void mark(boolean[] taken, int from, int to) {
        for (int m = Math.max(0, from); m < Math.min(taken.length, to); m++) taken[m] = true;
    }

    @Test
    void randomDaysAgreeWithTheMinuteOracleAndBookingsNeverOverlap() {
        Random r = new Random(SEED);
        int checkedStarts = 0;
        for (int iter = 0; iter < 1500; iter++) {
            int step = SlotEngine.ALLOWED_STEPS.get(r.nextInt(SlotEngine.ALLOWED_STEPS.size()));
            int open = 6 * 60 + r.nextInt(5 * 60);
            int close = Math.min(1440, open + 4 * 60 + r.nextInt(10 * 60));
            int staffStart = open + (r.nextBoolean() ? 0 : r.nextInt(90));
            int staffEnd = close - (r.nextBoolean() ? 0 : r.nextInt(90));
            Span work = staffStart < staffEnd ? new Span(staffStart, staffEnd) : null;
            Grid grid = new Grid(step, open);
            int earliest = r.nextInt(4) == 0 ? open + r.nextInt(300) : Integer.MIN_VALUE;

            boolean[] taken = new boolean[1440 + 200];
            List<Span> blocked = new ArrayList<>();
            for (int k = r.nextInt(3); k > 0; k--) {
                int s = open + r.nextInt(Math.max(1, close - open));
                Span b = new Span(s, Math.min(1440, s + 5 + r.nextInt(120)));
                blocked.add(b);
                mark(taken, b.start(), b.end());
            }
            List<Busy> busy = new ArrayList<>();
            for (int k = r.nextInt(6); k > 0; k--) {
                Need other = new Need(r.nextInt(3) == 0 ? r.nextInt(10) : 0, 10 + r.nextInt(110), 0,
                        r.nextInt(3) == 0 ? 0 : r.nextInt(25), 1);
                int s = open + r.nextInt(Math.max(1, close - open));
                Busy b = other.occupied(s);
                busy.add(b);
                mark(taken, b.start(), b.end());
            }
            Need need = new Need(r.nextInt(4) == 0 ? 5 : 0, 5 + r.nextInt(150), r.nextInt(5) == 0 ? 15 : 0,
                    r.nextInt(3) == 0 ? 0 : r.nextInt(31), 1);
            StaffDay day = new StaffDay(1, work, blocked, busy);

            List<Integer> starts = SlotEngine.starts(day, need, grid, earliest);
            List<Integer> expected = new ArrayList<>();
            for (int s = 0; s < 1440; s++) if (oracle(taken, work, need, grid, earliest, s)) expected.add(s);
            assertThat(starts).as("iteration %d", iter).isEqualTo(expected);

            for (int s : starts) {
                checkedStarts++;
                assertThat(grid.on(s)).isTrue();
                for (Busy b : busy) assertThat(need.occupiedStart(s) < b.end() && b.start() < need.occupiedEnd(s)).isFalse();
                for (Span b : blocked) assertThat(b.overlaps(need.occupiedStart(s), need.occupiedEnd(s))).isFalse();
                // the create path accepts it ...
                assertThat(SlotEngine.check(day, need, s, earliest, grid)).isEqualTo(SlotEngine.Reason.OK);
                // ... and once booked, the same start is gone and nothing booked overlaps the new booking
                List<Busy> after = new ArrayList<>(busy);
                after.add(need.occupied(s));
                StaffDay booked = new StaffDay(1, work, blocked, after);
                assertThat(SlotEngine.check(booked, need, s, earliest, grid)).isNotEqualTo(SlotEngine.Reason.OK);
                if (checkedStarts % 7 == 0) assertThat(SlotEngine.starts(booked, need, grid, earliest)).doesNotContain(s);
            }

            // Fill the day greedily, always booking the first offered start: occupied spans never intersect.
            List<Busy> fill = new ArrayList<>(busy);
            for (int guard = 0; guard < 300; guard++) {
                List<Integer> left = SlotEngine.starts(new StaffDay(1, work, blocked, fill), need, grid, earliest);
                if (left.isEmpty()) break;
                Busy nb = need.occupied(left.get(0));
                for (Busy b : fill) assertThat(nb.start() < b.end() && b.start() < nb.end()).isFalse();
                fill.add(nb);
            }
        }
        assertThat(checkedStarts).isGreaterThan(10_000);
    }
}
