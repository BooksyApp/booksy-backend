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
    public record Item(long serviceId, Long staffId, boolean auto) {
        public Item(long serviceId, Long staffId) {
            this(serviceId, staffId, staffId == null);
        }
    }
    public record Segment(int index, long serviceId, long staffId, boolean autoAssigned, LocalTime start, LocalTime end) {}
    public record Plan(List<Segment> segments, LocalTime start, LocalTime end, boolean parallel) {}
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
        Lookup lookup = new Lookup(ctx);
        List<Plan> out = new ArrayList<>();
        // The salon's own grid (step + opening-time anchor); the caller's step is ignored so the basket
        // offers exactly the start times a single service would.
        com.booksy.booking.availability.SlotEngine.Grid grid = availability.grid((int) ctx.businessId(), ctx.date());
        for (int m = grid.firstAtOrAfter(0); m < 24 * 60; m += grid.step()) {
            assign(ctx, items, LocalTime.of(m / 60, m % 60), lookup).ifPresent(out::add);
        }
        return out;
    }

    /** The same answer for one start; empty when it does not fit any more. */
    public Optional<Plan> plan(Ctx ctx, List<Item> items, LocalTime start) {
        int m = start.getHour() * 60 + start.getMinute();
        if (!availability.grid((int) ctx.businessId(), ctx.date()).on(m)) return Optional.empty();   // off the salon grid
        return assign(ctx, items, start, new Lookup(ctx));
    }

    /** First day from {@code from} (inclusive) within {@code days} on which the chain fits. */
    public Optional<LocalDate> nearestDate(Ctx base, List<Item> items, LocalDate from, int days) {
        for (int d = 0; d < days; d++) {
            LocalDate day = from.plusDays(d);
            Ctx c = new Ctx(base.businessId(), day, base.holderKey(), base.vip(), base.parallelAllowed(),
                    base.ranker(), base.minutes(), base.banned());
            if (!plans(c, items, 30).isEmpty()) return Optional.of(day);
        }
        return Optional.empty();
    }

    private Optional<Plan> assign(Ctx ctx, List<Item> items, LocalTime start, Lookup lookup) {
        if (items.isEmpty() || items.size() > MAX_ITEMS) return Optional.empty();
        int startMin = start.getHour() * 60 + start.getMinute();
        com.booksy.booking.availability.SlotEngine.ChainOracle oracle =
                new com.booksy.booking.availability.SlotEngine.ChainOracle() {
                    public List<Long> candidates(int step, long previousStaff) {
                        return BasketPlanner.this.candidates(ctx, items.get(step), step, previousStaff, lookup);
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
            out.add(new Segment(p.step(), items.get(p.step()).serviceId(), p.staffId(),
                    items.get(p.step()).auto(),
                    LocalTime.of(p.start() / 60, p.start() % 60), LocalTime.of(p.end() / 60, p.end() % 60)));
        }
        int end = 0;
        boolean parallel = false;
        for (Segment s : out) {
            end = Math.max(end, s.end().getHour() * 60 + s.end().getMinute());
            for (Segment o : out) {
                if (o.index() < s.index() && o.end().isAfter(s.start())) parallel = true;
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
