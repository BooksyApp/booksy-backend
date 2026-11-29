package com.booksy.booking.service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.booking.dto.AvailableMaster;
import com.booksy.booking.dto.DailySlots;
import com.booksy.platform.pricing.ServicePricing;

/**
 * FG-W3-01: availability and staffing for a package service (several specialists in one visit,
 * bridal / group packages).
 *
 * <p>A start time is offered only when every step, for every person, finds a specialist free for
 * its window. "Free" is asked of {@link AvailabilityCalculationService} per staff member and per
 * step service, the same calculator the single-service slot list uses — there is no separate SQL
 * for packages, so the list and the booking cannot disagree. Booking runs {@link #plan} again on
 * the server for the requested start and refuses it if it no longer fits.
 *
 * <p>Timeline per person: steps run one after another; a step flagged {@code parallel} starts
 * together with the previous one, and the next sequential step waits for the longest of the group.
 * Every person starts together. A specialist cannot take two overlapping steps, so a party fills
 * different specialists (any-specialist steps). A step with one REQUIRED specialist falls back to
 * sequential: that specialist serves the people one after another, each person's remaining steps
 * following the delayed one, and the plan's end moves out accordingly.
 */
@Service
public class PackagePlanner {

    /** Calculator grid used to ask "free at 10:45?"; package starts are offered on the package interval. */
    static final int GRID_MINUTES = 5;
    static final int DEFAULT_INTERVAL = 15;
    public static final int MAX_PARTY = 6;

    /**
     * One step. {@code offset}: minutes from the package start (previous steps and the waits between them);
     * {@code gapBefore}: the salon's "time between services" the client waits before this step (0 for the first
     * and for a step that runs alongside the previous one).
     */
    public record Step(int index, long serviceId, String name, Long staffId, boolean parallel,
                       int minutes, int offset, BigDecimal price, int gapBefore) {
        public Step(int index, long serviceId, String name, Long staffId, boolean parallel, int minutes, int offset,
                    BigDecimal price) {
            this(index, serviceId, name, staffId, parallel, minutes, offset, price, 0);
        }
    }

    public record Def(long packageServiceId, long businessId, String name, int maxParty, int interval,
                      List<Step> steps, int totalMinutes) {}

    public record Segment(int party, int step, long serviceId, long staffId, LocalTime start, LocalTime end) {}

    public record Plan(List<Segment> segments, LocalTime start, LocalTime end) {}

    private final JdbcTemplate jdbc;
    private final AvailabilityCalculationService availability;

    public PackagePlanner(JdbcTemplate jdbc, AvailabilityCalculationService availability) {
        this.jdbc = jdbc;
        this.availability = availability;
    }

    /** The package, or empty when the service is not one (or is not of this salon). */
    public Optional<Def> load(long businessId, long packageServiceId) {
        List<Map<String, Object>> head = jdbc.queryForList(
                "SELECT p.max_party_size, s.name, s.booking_interval, COALESCE(s.is_active, true) AS active "
                + "FROM visit_packages p JOIN services s ON s.id = p.service_id "
                + "WHERE p.service_id = ? AND s.business_id = ?", packageServiceId, businessId);
        if (head.isEmpty() || Boolean.FALSE.equals(head.get(0).get("active"))) return Optional.empty();
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT st.position, st.step_service_id, st.staff_id, st.parallel, st.gap_after_minutes, sv.name, sv.duration, "
                + ServicePricing.PAYABLE_PRICE.replace("s.", "sv.") + " AS price "
                + "FROM visit_package_steps st JOIN services sv ON sv.id = st.step_service_id "
                + "WHERE st.package_service_id = ? ORDER BY st.position", packageServiceId);
        if (rows.isEmpty()) return Optional.empty();
        List<Step> steps = new ArrayList<>();
        int groupStart = 0;
        int groupEnd = 0;
        int prevGap = 0;   // V416: the previous step's "time between services"
        for (int i = 0; i < rows.size(); i++) {
            Map<String, Object> r = rows.get(i);
            boolean parallel = i > 0 && Boolean.TRUE.equals(r.get("parallel"));
            int minutes = r.get("duration") instanceof Number n && n.intValue() > 0 ? n.intValue() : 60;
            int gapBefore = parallel || i == 0 ? 0 : prevGap;
            if (!parallel) groupStart = groupEnd + gapBefore;
            groupEnd = Math.max(groupEnd, groupStart + minutes);
            steps.add(new Step(i, ((Number) r.get("step_service_id")).longValue(), (String) r.get("name"),
                    r.get("staff_id") instanceof Number n ? n.longValue() : null, parallel, minutes, groupStart,
                    r.get("price") instanceof BigDecimal b ? b : BigDecimal.ZERO, gapBefore));
            prevGap = r.get("gap_after_minutes") instanceof Number g ? Math.max(0, g.intValue()) : 0;
        }
        int interval = head.get(0).get("booking_interval") instanceof Number n && n.intValue() > 0
                ? n.intValue() : DEFAULT_INTERVAL;
        int maxParty = Math.max(1, Math.min(MAX_PARTY, ((Number) head.get(0).get("max_party_size")).intValue()));
        return Optional.of(new Def(packageServiceId, businessId, (String) head.get(0).get("name"), maxParty,
                interval, steps, groupEnd));
    }

    /** Sum of the steps for the whole party, before the package's peak surcharge. */
    public static BigDecimal listTotal(Def def, int party) {
        BigDecimal one = BigDecimal.ZERO;
        for (Step s : def.steps()) one = one.add(s.price());
        return one.multiply(BigDecimal.valueOf(Math.max(1, party)));
    }

    /** Start times (HH:mm) at which the whole party fits. Empty when none do. */
    public List<String> slots(Def def, LocalDate date, int party, String holderKey, boolean vip) {
        int p = clampParty(def, party);
        SlotLookup lookup = new SlotLookup(def.businessId(), date, holderKey, vip);
        List<String> out = new ArrayList<>();
        for (int m = 0; m + def.totalMinutes() <= 24 * 60; m += def.interval()) {
            LocalTime start = LocalTime.of(m / 60, m % 60);
            if (assign(def, start, p, lookup).isPresent()) out.add(hhmm(start));
        }
        return out;
    }

    /** The same answer for one start, with who does what; empty when it does not fit any more. */
    public Optional<Plan> plan(Def def, LocalDate date, LocalTime start, int party, String holderKey, boolean vip) {
        int p = clampParty(def, party);
        return assign(def, start, p, new SlotLookup(def.businessId(), date, holderKey, vip));
    }

    /**
     * The staffing a salon can force when {@link #plan} finds nothing free: every step at its own
     * offset, the named specialist or else the candidate with the fewest segments so far, no
     * availability check. Only for the salon's confirmed override; the caller lists what clashes.
     * Empty when some step has nobody who could do it at all.
     */
    public Optional<Plan> forcedPlan(Def def, LocalTime start, int party) {
        int p = clampParty(def, party);
        int startMin = start.getHour() * 60 + start.getMinute();
        Map<Long, Integer> load = new HashMap<>();
        List<Segment> out = new ArrayList<>();
        for (int person = 0; person < p; person++) {
            for (Step step : def.steps()) {
                Long chosen = step.staffId();
                if (chosen == null) {
                    int best = Integer.MAX_VALUE;
                    for (AvailableMaster m : availability.staffForService((int) def.businessId(), (int) step.serviceId())) {
                        int l = load.getOrDefault((long) m.getId(), 0);
                        if (l < best) { best = l; chosen = (long) m.getId(); }
                    }
                }
                if (chosen == null) return Optional.empty();
                load.merge(chosen, 1, Integer::sum);
                int from = startMin + step.offset();
                int to = from + step.minutes();
                if (to > 24 * 60) return Optional.empty();
                out.add(new Segment(person, step.index(), step.serviceId(), chosen,
                        LocalTime.of(from / 60, from % 60), LocalTime.of(to / 60, to % 60)));
            }
        }
        return Optional.of(new Plan(out, start, start.plusMinutes(def.totalMinutes())));
    }

    private static int clampParty(Def def, int party) {
        if (party < 1 || party > def.maxParty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "partySize must be between 1 and " + def.maxParty() + " for this package");
        }
        return party;
    }

    private Optional<Plan> assign(Def def, LocalTime start, int party, SlotLookup lookup) {
        int startMin = start.getHour() * 60 + start.getMinute();
        Map<Long, List<int[]>> taken = new HashMap<>();   // staff -> [from, to) already given in this plan
        List<Segment> out = new ArrayList<>();
        int endMin = startMin + def.totalMinutes();
        for (int person = 0; person < party; person++) {
            // Everyone starts together (delay 0). Only when a step NAMES one specialist who is already
            // busy with an earlier person does this person wait for that specialist: the specialist
            // serves people one after another, and the person's later steps follow the delayed one.
            int delay = 0;
            for (Step step : def.steps()) {
                Segment placed = null;
                for (int d : delayOptions(step, startMin, delay, taken)) {
                    int from = startMin + step.offset() + d;
                    int to = from + step.minutes();
                    if (to > 24 * 60) break;
                    Long chosen = pickStaff(def, step, from, to, lookup, taken);
                    if (chosen == null) continue;
                    taken.computeIfAbsent(chosen, k -> new ArrayList<>()).add(new int[] {from, to});
                    placed = new Segment(person, step.index(), step.serviceId(), chosen,
                            LocalTime.of(from / 60, from % 60), LocalTime.of(to / 60, to % 60));
                    delay = d;
                    break;
                }
                if (placed == null) return Optional.empty();
                out.add(placed);
                endMin = Math.max(endMin, placed.end().getHour() * 60 + placed.end().getMinute());
            }
        }
        return Optional.of(new Plan(out, start, LocalTime.of(endMin / 60, endMin % 60)));
    }

    /**
     * Delays to try for a step, in order: the person's current delay first (parallel with the others),
     * then, only for a step with a required specialist, the moments that specialist becomes free.
     */
    private static List<Integer> delayOptions(Step step, int startMin, int delay, Map<Long, List<int[]>> taken) {
        List<Integer> out = new ArrayList<>();
        out.add(delay);
        if (step.staffId() == null) return out;
        int base = startMin + step.offset();
        List<Integer> later = new ArrayList<>();
        for (int[] w : taken.getOrDefault(step.staffId(), List.of())) {
            int d = w[1] - base;
            if (d > delay) later.add(d);
        }
        later.stream().distinct().sorted().forEach(out::add);
        return out;
    }

    private Long pickStaff(Def def, Step step, int from, int to, SlotLookup lookup, Map<Long, List<int[]>> taken) {
        Long chosen = null;
        int bestLoad = Integer.MAX_VALUE;
        for (long staffId : candidates(def, step, lookup)) {
            if (!lookup.freeAt(step.serviceId(), staffId, hhmm(LocalTime.of(from / 60, from % 60)))) continue;
            List<int[]> mine = taken.getOrDefault(staffId, List.of());
            boolean clash = false;
            for (int[] w : mine) {
                if (from < w[1] && w[0] < to) { clash = true; break; }
            }
            if (clash) continue;
            if (mine.size() < bestLoad) { bestLoad = mine.size(); chosen = staffId; }
        }
        return chosen;
    }

    private List<Long> candidates(Def def, Step step, SlotLookup lookup) {
        if (step.staffId() != null) return List.of(step.staffId());
        List<Long> ids = new ArrayList<>();
        for (AvailableMaster m : lookup.staffFor(step.serviceId())) ids.add((long) m.getId());
        return ids;
    }

    private static String hhmm(LocalTime t) {
        return String.format("%02d:%02d", t.getHour(), t.getMinute());
    }

    /** One calculator answer per (service, staff) for the day, asked lazily. */
    private final class SlotLookup {
        private final int business;
        private final LocalDate date;
        private final String holderKey;
        private final boolean vip;
        private final Map<String, Set<String>> free = new HashMap<>();
        private final Map<Long, List<AvailableMaster>> staff = new HashMap<>();

        SlotLookup(long business, LocalDate date, String holderKey, boolean vip) {
            this.business = (int) business;
            this.date = date;
            this.holderKey = holderKey;
            this.vip = vip;
        }

        List<AvailableMaster> staffFor(long serviceId) {
            return staff.computeIfAbsent(serviceId, id -> availability.staffForService(business, (int) serviceId));
        }

        boolean freeAt(long serviceId, long staffId, String hhmm) {
            Set<String> set = free.computeIfAbsent(serviceId + ":" + staffId, k -> {
                DailySlots ds = availability.calculateDailySlots(
                        business, (int) serviceId, date, (int) staffId, 0, holderKey, vip, GRID_MINUTES);
                return ds == null || ds.getAvailableSlots() == null
                        ? new HashSet<>() : new HashSet<>(ds.getAvailableSlots());
            });
            return set.contains(hhmm);
        }
    }
}
