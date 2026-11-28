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

    public BasketSearchService(BasketPlanner planner, StaffAssignmentService assignment, JdbcTemplate jdbc) {
        this.planner = planner;
        this.assignment = assignment;
        this.jdbc = jdbc;
    }

    public BasketPlanner planner() { return planner; }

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
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("serviceId", s.serviceId());
        m.put("staffId", s.staffId());
        m.put("staffName", memo == null ? staffName(s.staffId()) : name(memo, s.staffId()));
        m.put("staffAutoAssigned", s.autoAssigned());
        m.put("startTime", s.start().toString());
        m.put("endTime", s.end().toString());
        return m;
    }

    public Map<String, Object> slots(long businessId, LocalDate date, List<Item> items, String holderKey, boolean vip) {
        Memo memo = new Memo();
        boolean parallel = parallelAllowed(businessId);
        BasketPlanner.Ctx ctx = ctx(businessId, date, holderKey, vip, Set.of(), parallel, memo);
        List<Map<String, Object>> issues = issues(ctx, items, memo);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("date", date.toString());
        out.put("issues", issues);
        List<Map<String, Object>> slots = issues.isEmpty() ? daySlots(ctx, items, memo) : new ArrayList<>();
        out.put("slots", slots);
        out.put("allowParallel", ctx.parallelAllowed());
        Optional<LocalDate> nearest = Optional.empty();
        if (issues.isEmpty() && slots.isEmpty()) {
            nearest = planner.nearestDate(ctx, items, date.plusDays(1), 21);
        }
        out.put("nearestDate", nearest.map(LocalDate::toString).orElse(null));
        return out;
    }

    /**
     * A strip of days in one call: {@code days} consecutive dates from {@code from}, each with the same slot
     * shape as {@link #slots}. The salon's flags, the masters' durations and names, and the item issues (which
     * do not depend on the date) are looked up once for the strip instead of once per day.
     */
    public Map<String, Object> slotsRange(long businessId, LocalDate from, int days, List<Item> items,
                                          String holderKey, boolean vip) {
        Memo memo = new Memo();
        boolean parallel = parallelAllowed(businessId);
        BasketPlanner.Ctx first = ctx(businessId, from, holderKey, vip, Set.of(), parallel, memo);
        List<Map<String, Object>> issues = issues(first, items, memo);
        List<Map<String, Object>> out = new ArrayList<>();
        for (int d = 0; d < days; d++) {
            LocalDate date = from.plusDays(d);
            Map<String, Object> day = new LinkedHashMap<>();
            day.put("date", date.toString());
            day.put("slots", issues.isEmpty()
                    ? daySlots(ctx(businessId, date, holderKey, vip, Set.of(), parallel, memo), items, memo)
                    : new ArrayList<>());
            out.add(day);
        }
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("issues", issues);
        res.put("allowParallel", parallel);
        res.put("days", out);
        return res;
    }

    private List<Map<String, Object>> issues(BasketPlanner.Ctx ctx, List<Item> items, Memo memo) {
        List<Map<String, Object>> issues = new ArrayList<>();
        for (BasketPlanner.Issue i : planner.issues(ctx, items)) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("index", i.index());
            m.put("serviceId", i.serviceId());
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

    private List<Map<String, Object>> daySlots(BasketPlanner.Ctx ctx, List<Item> items, Memo memo) {
        List<Map<String, Object>> slots = new ArrayList<>();
        for (Plan p : planner.plans(ctx, items, 15)) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("startTime", p.start().toString());
            m.put("endTime", p.end().toString());
            m.put("parallel", p.parallel());
            List<Map<String, Object>> rows = new ArrayList<>();
            for (Segment s : p.segments()) rows.add(segmentRow(s, memo));
            m.put("items", rows);
            slots.add(m);
        }
        return slots;
    }
}
