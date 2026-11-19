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
        return new BasketPlanner.Ctx(businessId, date, holderKey, vip, parallelAllowed(businessId),
                ids -> assignment.rank(businessId, date, ids), this::minutes, banned);
    }

    /** What a master takes for a service: their own duration when the salon set one, else the service's. */
    int minutes(long serviceId, long staffId) {
        List<Integer> r = jdbc.queryForList(
                "SELECT COALESCE(ssa.duration_minutes, sv.duration_minutes) FROM services sv "
                + "LEFT JOIN service_staff_assignments ssa ON ssa.service_id = sv.id AND ssa.staff_id = ? "
                + "WHERE sv.id = ?", Integer.class, staffId, serviceId);
        return r.isEmpty() || r.get(0) == null || r.get(0) <= 0 ? 30 : r.get(0);
    }

    public String staffName(long staffId) {
        List<String> n = jdbc.queryForList("SELECT name FROM staff WHERE id = ?", String.class, staffId);
        return n.isEmpty() ? null : n.get(0);
    }

    public Map<String, Object> segmentRow(Segment s) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("serviceId", s.serviceId());
        m.put("staffId", s.staffId());
        m.put("staffName", staffName(s.staffId()));
        m.put("staffAutoAssigned", s.autoAssigned());
        m.put("startTime", s.start().toString());
        m.put("endTime", s.end().toString());
        return m;
    }

    public Map<String, Object> slots(long businessId, LocalDate date, List<Item> items, String holderKey, boolean vip) {
        BasketPlanner.Ctx ctx = ctx(businessId, date, holderKey, vip, Set.of());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("date", date.toString());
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
                w.put("name", staffName(id));
                who.add(w);
            }
            m.put("staffWhoCan", who);
            issues.add(m);
        }
        out.put("issues", issues);
        List<Map<String, Object>> slots = new ArrayList<>();
        if (issues.isEmpty()) {
            for (Plan p : planner.plans(ctx, items, 15)) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("startTime", p.start().toString());
                m.put("endTime", p.end().toString());
                m.put("parallel", p.parallel());
                List<Map<String, Object>> rows = new ArrayList<>();
                for (Segment s : p.segments()) rows.add(segmentRow(s));
                m.put("items", rows);
                slots.add(m);
            }
        }
        out.put("slots", slots);
        out.put("allowParallel", ctx.parallelAllowed());
        Optional<LocalDate> nearest = Optional.empty();
        if (issues.isEmpty() && slots.isEmpty()) {
            nearest = planner.nearestDate(ctx, items, date.plusDays(1), 21);
        }
        out.put("nearestDate", nearest.map(LocalDate::toString).orElse(null));
        return out;
    }
}
