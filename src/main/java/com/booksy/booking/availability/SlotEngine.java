package com.booksy.booking.availability;

import java.time.LocalTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeSet;

/**
 * The booking availability engine: pure integer-minute interval arithmetic, no Spring, no clock,
 * no database. Every time is a minute of the salon's local day (0 = 00:00, 1440 = the midnight
 * that ends the day) and every interval is half-open {@code [start, end)}, so a booking that ends
 * at 11:00 and one that starts at 11:00 do not overlap.
 *
 * <p>The slot list ({@code /slots}, {@code /basket/slots}) and the booking create path both ask
 * this class, so a time that is offered is a time that is accepted. The full specification is
 * {@code docs/availability-algorithm.md}.
 *
 * <ul>
 *   <li>A service request occupies the staff member for {@code [s - padBefore, s + serviceMinutes + bufferAfter)}
 *       ({@code serviceMinutes} already includes the selected add-ons).</li>
 *   <li>The client is in the salon for {@code [s, s + serviceMinutes + processingMinutes)}; that part must lie
 *       inside working hours. The cleanup buffer (and the before-padding) may run past closing / before
 *       opening, but never into time-off, a break or another booking.</li>
 *   <li>A start time is offered only on the salon's grid: {@code (s - anchor) mod step == 0}.</li>
 * </ul>
 */
public final class SlotEngine {

    private SlotEngine() {}

    public static final int DAY_MINUTES = 1440;
    /** The salon-configurable slot steps (Ayarlar > Onlayn rezerv > Vaxt addımı). */
    public static final List<Integer> ALLOWED_STEPS = List.of(5, 10, 15, 20, 25, 30);
    public static final int DEFAULT_STEP = 15;

    /** A half-open interval of minutes, {@code [start, end)}. */
    public record Span(int start, int end) {
        public Span {
            if (end < start) throw new IllegalArgumentException("end " + end + " < start " + start);
        }

        public boolean overlaps(int s, int e) {
            return s < end && start < e;
        }
    }

    /** Something already occupying the staff member, widened by its own padding / cleanup buffer. */
    public record Busy(int start, int end, boolean allowsParallel) {
        public static Busy strict(int start, int end) {
            return new Busy(start, end, false);
        }
    }

    /**
     * One staff member's day: the working window (salon hours intersected with the staff shift; null when
     * they do not work), blocked spans (time-off, breaks, recurring blocks) and busy spans (bookings, holds).
     */
    public record StaffDay(long staffId, Span work, List<Span> blocked, List<Busy> busy) {
        public StaffDay {
            blocked = blocked == null ? List.of() : List.copyOf(blocked);
            busy = busy == null ? List.of() : List.copyOf(busy);
        }
    }

    /**
     * What one service needs. {@code serviceMinutes}: staff working on the client (base duration plus
     * add-ons); {@code processingMinutes}: the client stays, staff is free (counted only for opening hours);
     * {@code bufferAfter}: cleanup / rest after the service ("Təmizlik vaxtı"); {@code parallelClients}:
     * 1 = one client at a time, 0 = no limit, n = at most n overlapping.
     */
    public record Need(int padBefore, int serviceMinutes, int processingMinutes, int bufferAfter, int parallelClients) {
        public Need {
            if (serviceMinutes <= 0) throw new IllegalArgumentException("serviceMinutes must be > 0");
            padBefore = Math.max(0, padBefore);
            processingMinutes = Math.max(0, processingMinutes);
            bufferAfter = Math.max(0, bufferAfter);
        }

        public static Need of(int serviceMinutes, int bufferAfter) {
            return new Need(0, serviceMinutes, 0, bufferAfter, 1);
        }

        /** When the client leaves (and when the next step of a chain may start). */
        public int clientEnd(int start) {
            return start + serviceMinutes + processingMinutes;
        }

        public int occupiedStart(int start) {
            return start - padBefore;
        }

        public int occupiedEnd(int start) {
            return start + serviceMinutes + bufferAfter;
        }

        /** The span an accepted booking at {@code start} blocks for everyone else. */
        public Busy occupied(int start) {
            return new Busy(occupiedStart(start), occupiedEnd(start), false);
        }
    }

    /** The salon's start-time grid: every {@code step} minutes counted from {@code anchor}. */
    public record Grid(int step, int anchor) {
        public Grid {
            if (step <= 0) throw new IllegalArgumentException("step must be > 0");
        }

        public boolean on(int minute) {
            return Math.floorMod(minute - anchor, step) == 0;
        }

        public int firstAtOrAfter(int minute) {
            return minute + Math.floorMod(anchor - minute, step);
        }
    }

    /** Why a start time is refused; {@link #OK} when it is bookable. Codes are the API's 409 reasons. */
    public enum Reason {
        OK, OFF_GRID, BELOW_LEAD_TIME, BEYOND_MAX_ADVANCE, CLOSED_DAY, STAFF_NOT_WORKING, OUTSIDE_HOURS, TIME_OFF,
        SLOT_TAKEN;

        /** Lower = closer to bookable; used to report the most useful reason over several staff. */
        public int specificity() {
            return switch (this) {
                case OK -> 0;
                case SLOT_TAKEN -> 1;
                case TIME_OFF -> 2;
                case OUTSIDE_HOURS -> 3;
                case STAFF_NOT_WORKING -> 4;
                case BELOW_LEAD_TIME -> 5;
                case OFF_GRID -> 6;
                case CLOSED_DAY -> 7;
                case BEYOND_MAX_ADVANCE -> 8;
            };
        }
    }

    /**
     * The one validity test. {@code earliest} is the first allowed start minute of this day (lead time and
     * "not in the past"; {@code Integer.MIN_VALUE} when the whole day is open, {@code DAY_MINUTES} or more when
     * none of it is). {@code grid} null skips the grid test (a chain's later steps start where the previous ends).
     */
    public static Reason check(StaffDay day, Need need, int start, int earliest, Grid grid) {
        if (grid != null && !grid.on(start)) return Reason.OFF_GRID;
        if (start < earliest) return Reason.BELOW_LEAD_TIME;
        if (day == null || day.work() == null || day.work().start() >= day.work().end()) {
            return Reason.STAFF_NOT_WORKING;
        }
        if (start < day.work().start() || need.clientEnd(start) > day.work().end()) return Reason.OUTSIDE_HOURS;
        int os = need.occupiedStart(start);
        int oe = need.occupiedEnd(start);
        for (Span b : day.blocked()) {
            if (b.overlaps(os, oe)) return Reason.TIME_OFF;
        }
        if (taken(day.busy(), os, oe, need.parallelClients())) return Reason.SLOT_TAKEN;
        return Reason.OK;
    }

    /** Every bookable start of this staff member's day, ascending, on the grid. */
    public static List<Integer> starts(StaffDay day, Need need, Grid grid, int earliest) {
        List<Integer> out = new ArrayList<>();
        if (day == null || day.work() == null) return out;
        int from = grid.firstAtOrAfter(Math.max(day.work().start(), earliest));
        for (int s = from; s < DAY_MINUTES && need.clientEnd(s) <= day.work().end(); s += grid.step()) {
            if (check(day, need, s, earliest, grid) == Reason.OK) out.add(s);
        }
        return out;
    }

    /** The union of {@link #starts} over several staff members (the "any staff" list). */
    public static TreeSet<Integer> startsAny(List<StaffDay> days, Map<Long, Need> needs, Grid grid, int earliest) {
        TreeSet<Integer> out = new TreeSet<>();
        for (StaffDay d : days) {
            Need n = needs.get(d.staffId());
            if (n != null) out.addAll(starts(d, n, grid, earliest));
        }
        return out;
    }

    /**
     * The free windows of a day, as documentation and for tests: work minus blocked minus strict busy spans.
     * A start {@code s} passes {@link #check} (one client at a time, no grid) exactly when
     * {@code [s - padBefore, s + serviceMinutes + bufferAfter)} lies inside one of these windows once the
     * window touching closing is allowed to extend past it for the buffer.
     */
    public static List<Span> freeWindows(StaffDay day) {
        List<Span> out = new ArrayList<>();
        if (day == null || day.work() == null) return out;
        out.add(day.work());
        List<Span> cuts = new ArrayList<>(day.blocked());
        for (Busy b : day.busy()) cuts.add(new Span(b.start(), b.end()));
        for (Span c : cuts) {
            List<Span> next = new ArrayList<>();
            for (Span w : out) {
                if (!w.overlaps(c.start(), c.end())) {
                    next.add(w);
                    continue;
                }
                if (w.start() < c.start()) next.add(new Span(w.start(), c.start()));
                if (c.end() < w.end()) next.add(new Span(c.end(), w.end()));
            }
            out = next;
        }
        out.sort((a, b) -> Integer.compare(a.start(), b.start()));
        return out;
    }

    static boolean taken(List<Busy> busy, int s, int e, int parallelClients) {
        int overlapping = 0;
        boolean strict = false;
        for (Busy b : busy) {
            if (s < b.end() && b.start() < e) {
                overlapping++;
                if (!b.allowsParallel()) strict = true;
            }
        }
        if (overlapping == 0) return false;
        return parallelClients == 1 || strict || (parallelClients > 0 && overlapping >= parallelClients);
    }

    // ── multi-service chains ────────────────────────────────────────────────

    /** What a chain search asks about each step; implemented over real data by the booking module. */
    public interface ChainOracle {
        /** Staff who may do step {@code step}, in the deterministic order to try them. */
        List<Long> candidates(int step, long previousStaff);

        /** Client minutes of the step with this staff member (start to end, add-ons and processing included). */
        int minutes(int step, long staffId);

        /** Cleanup buffer after the step (the staff member stays busy, the client may move on). */
        int bufferAfter(int step);

        /** Before-padding of the step. */
        default int padBefore(int step) {
            return 0;
        }

        /**
         * Minutes the client must wait after the previous step before this one starts (a combo's "time between
         * services"). The staff member is free meanwhile. 0 = back to back.
         */
        default int gapBefore(int step) {
            return 0;
        }

        /** Whether the staff member is free for the step at {@code start} against existing bookings. */
        boolean free(int step, long staffId, int start);

        /**
         * Whether the client may be in step {@code earlier} and step {@code later} at the same time (parallel
         * services on different staff). Only asked when the salon allows parallel work at all.
         */
        default boolean mayOverlap(int earlier, int later) {
            return true;
        }
    }

    public record Placement(int step, long staffId, int start, int end) {}

    /**
     * The first assignment (deterministic depth-first search with backtracking) of an ordered chain of services
     * starting at {@code start}; exhaustive within {@code nodeBudget}, so a start is refused only when no
     * assignment of staff to steps fits (a greedy first choice never hides a solution).
     *
     * <p>Step {@code i+1} starts when the client leaves step {@code i}; when the same staff member continues,
     * not before their cleanup buffer and the next step's before-padding have passed. {@code gaps} lets a later
     * step start a few minutes after that. Order of the tries for a step: back to back first (gap 0 for every
     * candidate, in candidate order, so the previous master keeps going when they can), then gap 5, then gap 10;
     * only when none of those completes the chain, and only with {@code parallelAllowed}, a step starts together
     * with the previous one on another staff member. A step never overlaps (for the client) an earlier step
     * unless that is such a parallel placement and {@link ChainOracle#mayOverlap} agrees; a staff member never
     * overlaps themselves (their padding and buffer included). {@link ChainOracle#gapBefore} is a wait the step
     * always keeps after the client's previous steps (the tolerated gaps come on top of it).
     * Empty when the chain does not fit or the node budget runs out.
     */
    public static Optional<List<Placement>> chain(int steps, int start, boolean parallelAllowed, int[] gaps,
                                                  int nodeBudget, ChainOracle oracle) {
        if (steps <= 0) return Optional.empty();
        List<Placement> out = new ArrayList<>();
        int[] nodes = {0};
        boolean ok = dfs(steps, 0, start, parallelAllowed, gaps == null ? new int[] {0} : gaps, nodeBudget,
                oracle, new HashMap<>(), out, nodes);
        return ok ? Optional.of(List.copyOf(out)) : Optional.empty();
    }

    private static boolean dfs(int steps, int idx, int start, boolean parallel, int[] gaps, int budget,
                               ChainOracle o, Map<Long, List<int[]>> taken, List<Placement> out, int[] nodes) {
        if (idx == steps) return true;
        Placement prev = idx == 0 ? null : out.get(idx - 1);
        // (from, staff) pairs in preference order: sequential by gap rank (candidate order within a rank),
        // then the parallel fallbacks.
        List<long[]> tries = new ArrayList<>();
        List<Long> cands = o.candidates(idx, prev == null ? -1L : prev.staffId());
        if (prev == null) {
            for (long staff : cands) tries.add(new long[] {start, staff});
        } else {
            int[] g = gaps.clone();
            java.util.Arrays.sort(g);
            java.util.Set<String> seen = new java.util.HashSet<>();
            int clientFree = 0;   // the client is free once every earlier step (parallel ones too) is over
            for (Placement p : out) clientFree = Math.max(clientFree, p.end());
            int minGap = Math.max(0, o.gapBefore(idx));
            clientFree += minGap;   // a required wait between services comes before any tolerated gap
            for (int gap : g) {
                for (long staff : cands) {
                    // A master already in this visit is free once their cleanup buffer (and this step's padding) passed.
                    int staffFree = Integer.MIN_VALUE;
                    for (int[] w : taken.getOrDefault(staff, List.of())) staffFree = Math.max(staffFree, w[1]);
                    int ready = staffFree == Integer.MIN_VALUE ? clientFree
                            : Math.max(clientFree, staffFree + Math.max(0, o.padBefore(idx)));
                    int f = ready + Math.max(0, gap);
                    if (seen.add(f + ":" + staff)) tries.add(new long[] {f, staff});
                }
            }
            if (parallel && minGap == 0) {   // a step with a required wait never runs alongside the previous one
                for (long staff : cands) {
                    if (staff != prev.staffId() && seen.add(prev.start() + ":" + staff)) {
                        tries.add(new long[] {prev.start(), staff});
                    }
                }
            }
        }
        for (long[] t : tries) {
            int from = (int) t[0];
            long staff = t[1];
            if (++nodes[0] > budget) return false;
            int to = from + o.minutes(idx, staff);
            if (to > DAY_MINUTES || to <= from || !o.free(idx, staff, from)) continue;
            boolean clash = false;
            // The client: never in two steps at once unless the salon allows it and the services agree.
            for (Placement p : out) {
                if (from < p.end() && p.start() < to && (!parallel || !o.mayOverlap(p.step(), idx))) {
                    clash = true;
                    break;
                }
            }
            if (clash) continue;
            int occFrom = from - Math.max(0, o.padBefore(idx));
            int occTo = to + Math.max(0, o.bufferAfter(idx));
            for (int[] w : taken.getOrDefault(staff, List.of())) {
                if (occFrom < w[1] && w[0] < occTo) {
                    clash = true;
                    break;
                }
            }
            if (clash) continue;
            taken.computeIfAbsent(staff, k -> new ArrayList<>()).add(new int[] {occFrom, occTo});
            out.add(new Placement(idx, staff, from, to));
            if (dfs(steps, idx + 1, start, parallel, gaps, budget, o, taken, out, nodes)) return true;
            if (nodes[0] > budget) return false;
            out.remove(out.size() - 1);
            List<int[]> l = taken.get(staff);
            l.remove(l.size() - 1);
        }
        return false;
    }

    // ── conversions ─────────────────────────────────────────────────────────

    /** A start-of-interval wall time as a minute of the day (seconds are dropped). */
    public static int startMinute(LocalTime t) {
        return t.toSecondOfDay() / 60;
    }

    /** An end-of-interval wall time: 00:00 and 23:59:59.x mean the midnight that ends the day (1440). */
    public static int endMinute(LocalTime t) {
        int sec = t.toSecondOfDay();
        if (sec == 0 || sec >= 86_399) return DAY_MINUTES;
        return (sec + 59) / 60; // a 10:30:20 end still blocks 10:30
    }

    public static String hhmm(int minute) {
        return String.format("%02d:%02d", minute / 60, minute % 60);
    }

    public static int parseHhmm(String s) {
        return Integer.parseInt(s.substring(0, 2)) * 60 + Integer.parseInt(s.substring(3, 5));
    }

    /** The salon step if it is one of the allowed values, else the default. */
    public static int normaliseStep(Integer step) {
        return step != null && ALLOWED_STEPS.contains(step) ? step : DEFAULT_STEP;
    }
}
