package com.booksy.booking.service;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.Function;

import org.springframework.stereotype.Service;

import com.booksy.booking.dto.AvailableMaster;
import com.booksy.booking.dto.DailySlots;

/**
 * One combined time search for a basket of services (each with its own master or "any").
 * Services run back to back in the customer's order (a 0/5/10 minute gap is tolerated when another
 * master only frees up a moment later); for an "any" item the salon's assignment rule orders the
 * candidates, except that the master who did the previous service goes first when they can do this
 * one too. The search backtracks over every master per item, so a start is offered whenever ANY
 * assignment fits. When the salon allows parallel work, two different masters may work on the client
 * at the same time, but only as a fallback when back to back does not fit at that start, and never
 * for two services of the same category (or the same service twice).
 * "Free" is asked of {@link AvailabilityCalculationService}, so the list and booking agree.
 */
@Service
public class BasketPlanner {

    /** Fine grid for "is this master free at this exact minute" (later steps start wherever the previous ended). */
    static final int GRID_MINUTES = 1;
    static final int[] GAPS = {0, 5, 10};
    static final int NODE_BUDGET = 20_000;
    public static final int MAX_ITEMS = 6;

    /**
     * One service of the basket. {@code staffId} null = "any". {@code auto}: the master was chosen by the system
     * (an "any" item, or one the app pinned to the master the slot list assigned), stored as auto-assigned.
     */
    public record Item(long serviceId, Long staffId, boolean auto, int gapBefore) {
        /** {@code gapBefore}: a combo step's required wait after the previous step (V416), 0 otherwise. */
        public Item {
            gapBefore = Math.max(0, gapBefore);
        }

        public Item(long serviceId, Long staffId, boolean auto) {
            this(serviceId, staffId, auto, 0);
        }

        public Item(long serviceId, Long staffId) {
            this(serviceId, staffId, staffId == null);
        }
    }
    public record Segment(int index, long serviceId, long staffId, boolean autoAssigned, LocalTime start, LocalTime end) {}
    public record Plan(List<Segment> segments, LocalTime start, LocalTime end, boolean parallel) {
        /** M-14: true when the services run in a different order than they were asked in. */
        public boolean reordered() {
            for (int i = 1; i < segments.size(); i++) {
                if (segments.get(i).index() < segments.get(i - 1).index()) return true;
            }
            return false;
        }
    }
    public record Issue(int index, long serviceId, String code, List<Long> staffWhoCan) {}

    /** Everything one search needs besides the items. */
    public record Ctx(long businessId, LocalDate date, String holderKey, boolean vip, boolean parallelAllowed,
                      Function<List<Long>, List<Long>> ranker,
                      BiFunction<Long, Long, Integer> minutes,   // (serviceId, staffId) -> minutes
                      Set<String> banned) {}                      // "index:staffId" an "any" item must not get

    private final AvailabilityCalculationService availability;

    public BasketPlanner(AvailabilityCalculationService availability) {
        this.availability = availability;
    }

    /** Items whose chosen master cannot do the service, or that nobody can do. Empty = fine. */
    public List<Issue> issues(Ctx ctx, List<Item> items) {
        List<Issue> out = new ArrayList<>();
        for (int i = 0; i < items.size(); i++) {
            Item it = items.get(i);
            List<Long> can = new ArrayList<>();
            for (AvailableMaster m : availability.staffForService((int) ctx.businessId(), (int) it.serviceId())) can.add((long) m.getId());
            if (can.isEmpty()) out.add(new Issue(i, it.serviceId(), "NO_STAFF", can));
            else if (it.staffId() != null && !can.contains(it.staffId())) out.add(new Issue(i, it.serviceId(), "STAFF_CANNOT_DO", can));
        }
        return out;
    }

    /** Every start time (on {@code step}-minute marks) at which the whole chain fits, with who does what. */
    public List<Plan> plans(Ctx ctx, List<Item> items, int step) {
        return plans(ctx, items, step, null, false);
    }

    /**
     * M-14: with {@code reorder}, a start the given order cannot serve is tried with the other orders too
     * (see {@link #assign}). {@code groups} (item index to block id, equal ids adjacent) keeps a combo's steps together.
     */
    public List<Plan> plans(Ctx ctx, List<Item> items, int step, int[] groups, boolean reorder) {
        Lookup lookup = new Lookup(ctx);
        List<Plan> out = new ArrayList<>();
        // The salon's own grid (step + opening-time anchor); the caller's step is ignored so the basket
        // offers exactly the start times a single service would.
        com.booksy.booking.availability.SlotEngine.Grid grid = gridFor(ctx, items);
        for (int m = grid.firstAtOrAfter(0); m < 24 * 60; m += grid.step()) {
            assign(ctx, items, groups, reorder, LocalTime.of(m / 60, m % 60), lookup).ifPresent(out::add);
        }
        return out;
    }

    /** The same answer for one start; empty when it does not fit any more. */
    public Optional<Plan> plan(Ctx ctx, List<Item> items, LocalTime start) {
        return plan(ctx, items, start, null, false);
    }

    public Optional<Plan> plan(Ctx ctx, List<Item> items, LocalTime start, int[] groups, boolean reorder) {
        int m = start.getHour() * 60 + start.getMinute();
        if (items.isEmpty() || !gridFor(ctx, items).on(m)) return Optional.empty();   // off the grid
        return assign(ctx, items, groups, reorder, start, new Lookup(ctx));
    }

    /**
     * The basket's start grid: the first service's own booking interval when it has one, else the salon's step,
     * so a one-service basket offers exactly what that service's slot list offers.
     */
    private com.booksy.booking.availability.SlotEngine.Grid gridFor(Ctx ctx, List<Item> items) {
        return items.isEmpty() ? availability.grid((int) ctx.businessId(), ctx.date())
                : availability.grid((int) ctx.businessId(), ctx.date(), items.get(0).serviceId());
    }

    /** First day from {@code from} (inclusive) within {@code days} on which the chain fits. */
    public Optional<LocalDate> nearestDate(Ctx base, List<Item> items, LocalDate from, int days) {
        return nearestDate(base, items, from, days, null, false);
    }

    public Optional<LocalDate> nearestDate(Ctx base, List<Item> items, LocalDate from, int days, int[] groups,
                                           boolean reorder) {
        for (int d = 0; d < days; d++) {
            LocalDate day = from.plusDays(d);
            Ctx c = new Ctx(base.businessId(), day, base.holderKey(), base.vip(), base.parallelAllowed(),
                    base.ranker(), base.minutes(), base.banned());
            if (!plans(c, items, 30, groups, reorder).isEmpty()) return Optional.of(day);
        }
        return Optional.empty();
    }

    /**
     * The given order first; when it has no solution and {@code reorder} is on, every other order of the blocks
     * (a combo's steps are one block, kept in their own order; at most 4 blocks, else only the given order),
     * keeping the one that ends earliest (the first found on a tie). Segments come back in running order, each
     * carrying the index its item had in {@code items}.
     */
    private Optional<Plan> assign(Ctx ctx, List<Item> items, int[] groups, boolean reorder, LocalTime start,
                                  Lookup lookup) {
        int n = items.size();
        if (n == 0 || n > MAX_ITEMS) return Optional.empty();
        int[] identity = new int[n];
        for (int i = 0; i < n; i++) identity[i] = i;
        Optional<Plan> given = solve(ctx, items, identity, start, lookup);
        if (given.isPresent() || !reorder) return given;
        List<List<Integer>> blocks = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            if (i > 0 && groups != null && groups.length == n && groups[i] == groups[i - 1]) {
                blocks.get(blocks.size() - 1).add(i);
            } else {
                blocks.add(new ArrayList<>(List.of(i)));
            }
        }
        if (blocks.size() < 2 || blocks.size() > 4) return Optional.empty();
        Plan best = null;
        for (List<Integer> perm : permutations(blocks.size())) {
            int[] order = new int[n];
            int k = 0;
            for (int b : perm) for (int i : blocks.get(b)) order[k++] = i;
            if (java.util.Arrays.equals(order, identity)) continue;
            Optional<Plan> p = solve(ctx, items, order, start, lookup);
            if (p.isPresent() && (best == null || p.get().end().isBefore(best.end()))) best = p.get();
        }
        return Optional.ofNullable(best);
    }

    /** All orders of 0..n-1, lexicographic. */
    private static List<List<Integer>> permutations(int n) {
        List<List<Integer>> out = new ArrayList<>();
        permute(new ArrayList<>(), new boolean[n], n, out);
        return out;
    }

    private static void permute(List<Integer> cur, boolean[] used, int n, List<List<Integer>> out) {
        if (cur.size() == n) {
            out.add(new ArrayList<>(cur));
            return;
        }
        for (int i = 0; i < n; i++) {
            if (used[i]) continue;
            used[i] = true;
            cur.add(i);
            permute(cur, used, n, out);
            cur.remove(cur.size() - 1);
            used[i] = false;
        }
    }

    /** One chain in the given running order; {@code order[step]} is the index the step's item had in the request. */
    private Optional<Plan> solve(Ctx ctx, List<Item> asked, int[] order, LocalTime start, Lookup lookup) {
        List<Item> items = new ArrayList<>();
        for (int o : order) items.add(asked.get(o));
        int startMin = start.getHour() * 60 + start.getMinute();
        com.booksy.booking.availability.SlotEngine.ChainOracle oracle =
                new com.booksy.booking.availability.SlotEngine.ChainOracle() {
                    public List<Long> candidates(int step, long previousStaff) {
                        return BasketPlanner.this.candidates(ctx, items.get(step), order[step], previousStaff, lookup);
                    }

                    public int minutes(int step, long staffId) {
                        return ctx.minutes().apply(items.get(step).serviceId(), staffId);
                    }

                    public int bufferAfter(int step) {
                        return lookup.buffer(items.get(step).serviceId());
                    }

                    public int padBefore(int step) {
                        return lookup.pad(items.get(step).serviceId());
                    }

                    public int gapBefore(int step) {
                        return items.get(step).gapBefore();
                    }

                    public boolean free(int step, long staffId, int from) {
                        return lookup.freeAt(items.get(step).serviceId(), staffId, hhmm(from));
                    }

                    public boolean mayOverlap(int earlier, int later) {
                        long a = items.get(earlier).serviceId();
                        long b = items.get(later).serviceId();
                        if (a == b) return false;
                        Long ca = lookup.category(a);
                        return ca == null || !ca.equals(lookup.category(b));
                    }
                };
        Optional<List<com.booksy.booking.availability.SlotEngine.Placement>> placed =
                com.booksy.booking.availability.SlotEngine.chain(items.size(), startMin, ctx.parallelAllowed(), GAPS,
                        NODE_BUDGET, oracle);
        if (placed.isEmpty()) return Optional.empty();
        List<Segment> out = new ArrayList<>();
        for (com.booksy.booking.availability.SlotEngine.Placement p : placed.get()) {
            out.add(new Segment(order[p.step()], items.get(p.step()).serviceId(), p.staffId(),
                    items.get(p.step()).auto(),
                    LocalTime.of(p.start() / 60, p.start() % 60), LocalTime.of(p.end() / 60, p.end() % 60)));
        }
        int end = 0;
        boolean parallel = false;
        for (int i = 0; i < out.size(); i++) {
            Segment s = out.get(i);
            end = Math.max(end, s.end().getHour() * 60 + s.end().getMinute());
            for (int j = 0; j < i; j++) {
                if (out.get(j).end().isAfter(s.start())) parallel = true;
            }
        }
        return Optional.of(new Plan(out, start, LocalTime.of(end / 60, end % 60), parallel));
    }

    private List<Long> candidates(Ctx ctx, Item it, int idx, long prevStaff, Lookup lookup) {
        if (it.staffId() != null) return List.of(it.staffId());
        List<Long> eligible = new ArrayList<>();
        for (AvailableMaster m : lookup.staffFor(it.serviceId())) {
            if (!ctx.banned().contains(idx + ":" + m.getId())) eligible.add((long) m.getId());
        }
        List<Long> ranked = new ArrayList<>(ctx.ranker().apply(eligible));
        if (prevStaff > 0 && ranked.remove(prevStaff)) ranked.add(0, prevStaff);   // same master keeps going
        return ranked;
    }

    private static String hhmm(int min) {
        return String.format("%02d:%02d", min / 60, min % 60);
    }

    private final class Lookup {
        private final Ctx ctx;
        private final Map<String, Set<String>> free = new HashMap<>();
        private final Map<Long, List<AvailableMaster>> staff = new HashMap<>();

        private final Map<Long, Integer> buffers = new HashMap<>();
        private final Map<Long, Integer> pads = new HashMap<>();
        private final Map<Long, Optional<Long>> categories = new HashMap<>();

        Long category(long serviceId) {
            return categories.computeIfAbsent(serviceId, id -> Optional.ofNullable(availability.serviceCategory(id)))
                    .orElse(null);
        }

        Lookup(Ctx ctx) { this.ctx = ctx; }

        int buffer(long serviceId) { return buffers.computeIfAbsent(serviceId, availability::bufferAfter); }

        int pad(long serviceId) { return pads.computeIfAbsent(serviceId, availability::padBefore); }

        List<AvailableMaster> staffFor(long serviceId) {
            return staff.computeIfAbsent(serviceId,
                    id -> availability.staffForService((int) ctx.businessId(), (int) serviceId));
        }

        boolean freeAt(long serviceId, long staffId, String hhmm) {
            Set<String> set = free.computeIfAbsent(serviceId + ":" + staffId, k -> {
                DailySlots ds = availability.calculateDailySlots((int) ctx.businessId(), (int) serviceId, ctx.date(),
                        (int) staffId, 0, ctx.holderKey(), ctx.vip(), GRID_MINUTES);
                return ds == null || ds.getAvailableSlots() == null ? new HashSet<>() : new HashSet<>(ds.getAvailableSlots());
            });
            return set.contains(hhmm);
        }
    }
}
