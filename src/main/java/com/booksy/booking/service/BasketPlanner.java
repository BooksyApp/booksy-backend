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
 * Services run back to back (a 0/5/10 minute gap is tolerated when another master only frees up
 * a moment later); for an "any" item the salon's assignment rule orders the candidates, except
 * that the master who did the previous service goes first when they can do this one too. When
 * the salon allows it, two different masters may work at the same time (parallel).
 * "Free" is asked of {@link AvailabilityCalculationService}, so the list and booking agree.
 */
@Service
public class BasketPlanner {

    static final int GRID_MINUTES = 5;
    static final int[] GAPS = {0, 5, 10};
    static final int NODE_BUDGET = 3000;
    public static final int MAX_ITEMS = 6;

    public record Item(long serviceId, Long staffId) {}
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
        for (int m = 6 * 60; m < 24 * 60; m += Math.max(5, step)) {
            assign(ctx, items, LocalTime.of(m / 60, m % 60), lookup).ifPresent(out::add);
        }
        return out;
    }

    /** The same answer for one start; empty when it does not fit any more. */
    public Optional<Plan> plan(Ctx ctx, List<Item> items, LocalTime start) {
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
        int[] nodes = {0};
        List<Segment> out = new ArrayList<>();
        if (!dfs(ctx, items, 0, start.getHour() * 60 + start.getMinute(), -1, -1L, lookup,
                new HashMap<>(), out, nodes)) return Optional.empty();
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

    private boolean dfs(Ctx ctx, List<Item> items, int idx, int startMin, int prevStartMin, long prevStaff,
                        Lookup lookup, Map<Long, List<int[]>> taken, List<Segment> out, int[] nodes) {
        if (idx == items.size()) return true;
        int prevEnd = idx == 0 ? startMin : out.get(idx - 1).end().getHour() * 60 + out.get(idx - 1).end().getMinute();
        List<Integer> froms = new ArrayList<>();
        if (idx == 0) froms.add(startMin);
        else {
            if (ctx.parallelAllowed()) froms.add(prevStartMin);
            for (int g : GAPS) froms.add(prevEnd + g);
        }
        Item it = items.get(idx);
        for (int from : froms) {
            for (long staff : candidates(ctx, it, idx, prevStaff, lookup)) {
                if (++nodes[0] > NODE_BUDGET) return false;
                int to = from + ctx.minutes().apply(it.serviceId(), staff);
                if (to > 24 * 60 || !lookup.freeAt(it.serviceId(), staff, hhmm(from))) continue;
                boolean clash = false;
                for (int[] w : taken.getOrDefault(staff, List.of())) {
                    if (from < w[1] && w[0] < to) { clash = true; break; }
                }
                if (clash) continue;
                taken.computeIfAbsent(staff, k -> new ArrayList<>()).add(new int[] {from, to});
                out.add(new Segment(idx, it.serviceId(), staff, it.staffId() == null,
                        LocalTime.of(from / 60, from % 60), LocalTime.of(to / 60, to % 60)));
                if (dfs(ctx, items, idx + 1, startMin, from, staff, lookup, taken, out, nodes)) return true;
                out.remove(out.size() - 1);
                List<int[]> l = taken.get(staff);
                l.remove(l.size() - 1);
            }
        }
        return false;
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

        Lookup(Ctx ctx) { this.ctx = ctx; }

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
