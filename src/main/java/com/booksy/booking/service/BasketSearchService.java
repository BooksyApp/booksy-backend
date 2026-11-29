package com.booksy.booking.service;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import com.booksy.booking.service.BasketPlanner.Item;
import com.booksy.booking.service.BasketPlanner.Plan;
import com.booksy.booking.service.BasketPlanner.Segment;

/** The public side of the multi-service basket: builds the search context and the slot answer. */
@Service
public class BasketSearchService {

    private final BasketPlanner planner;
    private final StaffAssignmentService assignment;
    private final JdbcTemplate jdbc;
    private final ComboExpander combos;

    public BasketSearchService(BasketPlanner planner, StaffAssignmentService assignment, JdbcTemplate jdbc,
                               ComboExpander combos) {
        this.planner = planner;
        this.assignment = assignment;
        this.jdbc = jdbc;
        this.combos = combos;
    }

    /** B-05: the basket with every combo replaced by its steps (see {@link ComboExpander}). */
    public ComboExpander.Expanded expand(long businessId, List<Item> items) {
        return combos.expand(businessId, items);
    }

    public BasketPlanner planner() { return planner; }

    /** The requested item each expanded item came from (a combo's steps share one): the planner moves those as a block. */
    public static int[] groupsOf(ComboExpander.Expanded ex) {
        int[] g = new int[ex.origins().size()];
        for (int i = 0; i < g.length; i++) g[i] = ex.origins().get(i).index();
        return g;
    }

    public boolean parallelAllowed(long businessId) {
        List<Boolean> r = jdbc.queryForList(
                "SELECT allow_parallel_services FROM businesses WHERE id = ?", Boolean.class, businessId);
        return !r.isEmpty() && Boolean.TRUE.equals(r.get(0));
    }

    public BasketPlanner.Ctx ctx(long businessId, LocalDate date, String holderKey, boolean vip, Set<String> banned) {
        // The booking paths use this one unmemoized: rankings move as the visit's own rows are saved.
        return new BasketPlanner.Ctx(businessId, date, holderKey, vip, parallelAllowed(businessId),
                ids -> assignment.rank(businessId, date, ids), this::minutes, banned);
    }

    /**
     * One read-only search's answers that do not change while it runs. The planner asks "how long does this master take"
     * and "who goes first" for every candidate start of the day, which used to be a query each time.
     */
    static final class Memo {
        final Map<String, Integer> minutes = new java.util.HashMap<>();
        final Map<Long, String> names = new java.util.HashMap<>();
        final Map<String, Object[]> prices = new java.util.HashMap<>();
    }

    private BasketPlanner.Ctx ctx(long businessId, LocalDate date, String holderKey, boolean vip, Set<String> banned,
                                  boolean parallel, Memo memo) {
        Map<List<Long>, List<Long>> ranked = new java.util.HashMap<>();
        return new BasketPlanner.Ctx(businessId, date, holderKey, vip, parallel,
                ids -> ranked.computeIfAbsent(List.copyOf(ids), k -> assignment.rank(businessId, date, k)),
                (sid, stf) -> memo.minutes.computeIfAbsent(sid + ":" + stf, k -> minutes(sid, stf)), banned);
    }

    private String name(Memo memo, long staffId) {
        if (memo.names.containsKey(staffId)) return memo.names.get(staffId);
        String n = staffName(staffId);
        memo.names.put(staffId, n);
        return n;
    }

    /** What a master takes for a service: their own duration when the salon set one, else the service's. */
    int minutes(long serviceId, long staffId) {
        List<Integer> r = jdbc.queryForList(
                "SELECT COALESCE(ssa.duration_minutes, sv.duration) FROM services sv "
                + "LEFT JOIN service_staff_assignments ssa ON ssa.service_id = sv.id AND ssa.staff_id = ? "
                + "WHERE sv.id = ?", Integer.class, staffId, serviceId);
        return r.isEmpty() || r.get(0) == null || r.get(0) <= 0 ? 30 : r.get(0);
    }

    public String staffName(long staffId) {
        List<String> n = jdbc.queryForList("SELECT name FROM staff WHERE id = ?", String.class, staffId);
        return n.isEmpty() ? null : n.get(0);
    }

    public Map<String, Object> segmentRow(Segment s) {
        return segmentRow(s, null);
    }

    private Map<String, Object> segmentRow(Segment s, Memo memo) {
        return segmentRow(s, memo, null);
    }

    private Map<String, Object> segmentRow(Segment s, Memo memo, ComboExpander.Origin origin) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("serviceId", s.serviceId());
        m.put("staffId", s.staffId());
        m.put("staffName", memo == null ? staffName(s.staffId()) : name(memo, s.staffId()));
        m.put("staffAutoAssigned", s.autoAssigned());
        m.put("startTime", s.start().toString());
        m.put("endTime", s.end().toString());
        if (memo != null) {
            // The master's own price when the salon set one, else the service's; what the cart will charge.
            Object[] p = memo.prices.computeIfAbsent(s.serviceId() + ":" + s.staffId(),
                    k -> priceOf(s.serviceId(), s.staffId()));
            m.put("price", p[0]);
            m.put("priceType", p[1]);
        }
        if (origin != null && origin.packageId() != null) {   // a step of a combo: the app groups by packageId
            m.put("packageId", origin.packageId());
            m.put("packageName", origin.packageName());
        }
        return m;
    }

    /** {price, priceType} of a service for a master: their own price when set, else the (offer-adjusted) service price. */
    private Object[] priceOf(long serviceId, long staffId) {
        List<Map<String, Object>> r = jdbc.queryForList(
                "SELECT ssa.price AS own, " + com.booksy.platform.pricing.ServicePricing.PAYABLE_PRICE
                + " AS price, s.price_type FROM services s "
                + "LEFT JOIN service_staff_assignments ssa ON ssa.service_id = s.id AND ssa.staff_id = ? "
                + "WHERE s.id = ?", staffId, serviceId);
        if (r.isEmpty()) return new Object[] {null, null};
        Object own = r.get(0).get("own");
        return new Object[] {own != null ? own : r.get(0).get("price"), r.get(0).get("price_type")};
    }

    public Map<String, Object> slots(long businessId, LocalDate date, List<Item> asked, String holderKey, boolean vip) {
        return slots(businessId, date, asked, holderKey, vip, false);
    }

    /** {@code team}: the caller is the salon's own owner/staff, for whom "online booking off" does not apply. */
    public Map<String, Object> slots(long businessId, LocalDate date, List<Item> asked, String holderKey, boolean vip,
                                     boolean team) {
        Memo memo = new Memo();
        ComboExpander.Expanded ex = combos.expand(businessId, asked);
        List<Item> items = ex.items();
        boolean parallel = parallelAllowed(businessId);
        BasketPlanner.Ctx ctx = ctx(businessId, date, holderKey, vip, Set.of(), parallel, memo);
        List<Map<String, Object>> issues = issues(ctx, asked, ex, memo, team);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("date", date.toString());
        out.put("issues", issues);
        List<Map<String, Object>> slots = issues.isEmpty() ? daySlots(ctx, ex, memo) : new ArrayList<>();
        out.put("slots", slots);
        out.put("allowParallel", ctx.parallelAllowed());
        Optional<LocalDate> nearest = Optional.empty();
        if (issues.isEmpty() && slots.isEmpty()) {
            nearest = planner.nearestDate(ctx, items, date.plusDays(1), 21, groupsOf(ex), true);
        }
        out.put("nearestDate", nearest.map(LocalDate::toString).orElse(null));
        return out;
    }

    /**
     * A strip of days in one call: {@code days} consecutive dates from {@code from}, each with the same slot
     * shape as {@link #slots}. The salon's flags, the masters' durations and names, and the item issues (which
     * do not depend on the date) are looked up once for the strip instead of once per day.
     */
    public Map<String, Object> slotsRange(long businessId, LocalDate from, int days, List<Item> asked,
                                          String holderKey, boolean vip) {
        return slotsRange(businessId, from, days, asked, holderKey, vip, false);
    }

    public Map<String, Object> slotsRange(long businessId, LocalDate from, int days, List<Item> asked,
                                          String holderKey, boolean vip, boolean team) {
        Memo memo = new Memo();
        ComboExpander.Expanded ex = combos.expand(businessId, asked);
        List<Item> items = ex.items();
        boolean parallel = parallelAllowed(businessId);
        BasketPlanner.Ctx first = ctx(businessId, from, holderKey, vip, Set.of(), parallel, memo);
        List<Map<String, Object>> issues = issues(first, asked, ex, memo, team);
        List<Map<String, Object>> out = new ArrayList<>();
        for (int d = 0; d < days; d++) {
            LocalDate date = from.plusDays(d);
            Map<String, Object> day = new LinkedHashMap<>();
            day.put("date", date.toString());
            day.put("slots", issues.isEmpty()
                    ? daySlots(ctx(businessId, date, holderKey, vip, Set.of(), parallel, memo), ex, memo)
                    : new ArrayList<>());
            out.add(day);
        }
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("issues", issues);
        res.put("allowParallel", parallel);
        res.put("days", out);
        return res;
    }

    private List<Map<String, Object>> issues(BasketPlanner.Ctx ctx, List<Item> asked, ComboExpander.Expanded ex,
                                             Memo memo, boolean team) {
        List<Map<String, Object>> issues = new ArrayList<>();
        // m-11: a service with online booking OFF is refused here exactly as the cart refuses it.
        // The salon's own team books it by hand (walk-in, reschedule), so for them it is not an issue.
        for (int i = 0; i < asked.size() && !team; i++) {
            List<Boolean> visible = jdbc.queryForList(
                    "SELECT COALESCE(is_visible, true) FROM services WHERE id = ? AND business_id = ?",
                    Boolean.class, asked.get(i).serviceId(), ctx.businessId());
            if (visible.isEmpty() || !Boolean.TRUE.equals(visible.get(0))) {
                issues.add(simpleIssue(i, asked.get(i).serviceId(), "ONLINE_BOOKING_OFF"));
            }
        }
        // B-05: a combo that cannot be expanded is never offered.
        for (ComboExpander.Problem p : ex.problems()) issues.add(simpleIssue(p.index(), p.serviceId(), p.code()));
        if (!issues.isEmpty()) return issues;
        for (BasketPlanner.Issue i : planner.issues(ctx, ex.items())) {
            Map<String, Object> m = new LinkedHashMap<>();
            ComboExpander.Origin o = ex.origins().get(i.index());
            m.put("index", o.index());
            m.put("serviceId", i.serviceId());
            if (o.packageId() != null) m.put("packageId", o.packageId());
            m.put("code", i.code());
            List<Map<String, Object>> who = new ArrayList<>();
            for (long id : i.staffWhoCan()) {
                Map<String, Object> w = new LinkedHashMap<>();
                w.put("staffId", id);
                w.put("name", name(memo, id));
                who.add(w);
            }
            m.put("staffWhoCan", who);
            issues.add(m);
        }
        return issues;
    }

    private static Map<String, Object> simpleIssue(int index, long serviceId, String code) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("index", index);
        m.put("serviceId", serviceId);
        m.put("code", code);
        m.put("staffWhoCan", new ArrayList<>());
        return m;
    }

    private List<Map<String, Object>> daySlots(BasketPlanner.Ctx ctx, ComboExpander.Expanded ex, Memo memo) {
        List<Item> items = ex.items();
        List<Map<String, Object>> slots = new ArrayList<>();
        for (Plan p : planner.plans(ctx, items, 15, groupsOf(ex), true)) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("startTime", p.start().toString());
            m.put("endTime", p.end().toString());
            m.put("parallel", p.parallel());
            m.put("reordered", p.reordered());   // M-14: the items below are in the order they will run
            List<Map<String, Object>> rows = new ArrayList<>();
            for (Segment s : p.segments()) rows.add(segmentRow(s, memo, ex.origins().get(s.index())));
            m.put("items", rows);
            slots.add(m);
        }
        return slots;
    }
}
