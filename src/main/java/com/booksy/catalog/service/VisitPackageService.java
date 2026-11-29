package com.booksy.catalog.service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.platform.ids.api.IdRefs;
import com.booksy.platform.ids.api.PublicIdKind;
import com.booksy.platform.ids.api.PublicIds;

/**
 * FG-W3-01: the definition of a package service - ordered steps, each a real service with its own
 * duration and price, done by a required specialist or by anyone who has the skill, one after the
 * other or alongside the previous step; plus how many people one booking may cover (1-6).
 *
 * <p>A package is an ordinary row in {@code services} that is also listed in {@code visit_packages}
 * (not to be confused with {@code service_packages}, the prepaid session packs). Availability and
 * booking live in the booking module; this is only the salon's editor and the public description.
 */
@Service
@RequiredArgsConstructor
public class VisitPackageService {

    static final int MAX_STEPS = 10;
    static final int MAX_PARTY = 6;
    /** Longest "time between services" after one step (V416 check constraint). */
    static final int MAX_GAP = 720;

    private final JdbcTemplate jdbc;
    private final PublicIds publicIds;

    /** Every package of the salon (the hub lists them all; the public page only the bookable ones). */
    public List<Map<String, Object>> forBusiness(long businessId, boolean publicOnly) {
        List<Map<String, Object>> heads = jdbc.queryForList(
                "SELECT p.service_id, p.max_party_size FROM visit_packages p JOIN services s ON s.id = p.service_id "
                + "WHERE s.business_id = ? AND COALESCE(s.is_active, true) "
                + (publicOnly ? "AND COALESCE(s.is_visible, true) " : "") + "ORDER BY s.name", businessId);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> h : heads) {
            out.add(describe(((Number) h.get("service_id")).longValue(), ((Number) h.get("max_party_size")).intValue()));
        }
        return out;
    }

    /** One package, or null when the service is not one of this salon's packages. */
    public Map<String, Object> get(long businessId, long serviceId) {
        requireOwned(businessId, serviceId);
        List<Integer> party = jdbc.queryForList("SELECT max_party_size FROM visit_packages WHERE service_id = ?",
                Integer.class, serviceId);
        return party.isEmpty() ? null : describe(serviceId, party.get(0));
    }

    private Map<String, Object> describe(long serviceId, int maxParty) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT st.position, st.step_service_id, st.staff_id, st.parallel, st.gap_after_minutes, sv.name AS service_name, "
                + "sv.duration, " + com.booksy.platform.pricing.ServicePricing.PAYABLE_PRICE.replace("s.", "sv.")
                + " AS price, sf.name AS staff_name "
                + "FROM visit_package_steps st JOIN services sv ON sv.id = st.step_service_id "
                + "LEFT JOIN staff sf ON sf.id = st.staff_id WHERE st.package_service_id = ? ORDER BY st.position",
                serviceId);
        List<Long> serviceIds = new ArrayList<>();
        List<Long> staffIds = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            serviceIds.add(((Number) r.get("step_service_id")).longValue());
            if (r.get("staff_id") instanceof Number n) staffIds.add(n.longValue());
        }
        Map<Long, UUID> svcPublic = publicIds.toPublicAll(PublicIdKind.SERVICE, serviceIds);
        Map<Long, UUID> staffPublic = staffIds.isEmpty() ? Map.of() : publicIds.toPublicAll(PublicIdKind.STAFF, staffIds);

        List<Map<String, Object>> steps = new ArrayList<>();
        BigDecimal price = BigDecimal.ZERO;
        int groupStart = 0;
        int groupEnd = 0;
        int index = 0;
        int gapBefore = 0;   // the previous step's "time between services"
        for (Map<String, Object> r : rows) {
            boolean parallel = index > 0 && Boolean.TRUE.equals(r.get("parallel"));
            int minutes = r.get("duration") instanceof Number n && n.intValue() > 0 ? n.intValue() : 60;
            int gapAfter = gapOf(r.get("gap_after_minutes"));
            if (!parallel) groupStart = groupEnd + (index > 0 ? gapBefore : 0);
            groupEnd = Math.max(groupEnd, groupStart + minutes);
            gapBefore = gapAfter;
            BigDecimal p = r.get("price") instanceof BigDecimal b ? b : BigDecimal.ZERO;
            price = price.add(p);
            Map<String, Object> step = new LinkedHashMap<>();
            step.put("position", index);
            step.put("serviceId", svcPublic.get(((Number) r.get("step_service_id")).longValue()));
            step.put("serviceName", r.get("service_name"));
            Long staff = r.get("staff_id") instanceof Number n ? n.longValue() : null;
            step.put("staffId", staff == null ? null : staffPublic.get(staff));
            step.put("staffName", r.get("staff_name"));
            step.put("parallel", parallel);
            step.put("durationMinutes", minutes);
            step.put("gapAfterMinutes", gapAfter);
            step.put("offsetMinutes", groupStart);
            step.put("price", p);
            steps.add(step);
            index++;
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("serviceId", publicIds.toPublic(PublicIdKind.SERVICE, serviceId));
        out.put("maxPartySize", maxParty);
        out.put("steps", steps);
        out.put("totalDurationMinutes", groupEnd);
        out.put("totalPrice", price);
        return out;
    }

    /**
     * Replace the package definition. {@code steps} empty turns the service back into an ordinary
     * one. Every id is checked against this salon: the tenant filter scopes the request, this
     * stops a well-formed one from pointing at somebody else's menu or staff.
     */
    @Transactional
    public Map<String, Object> save(long businessId, long serviceId, Integer maxPartySize,
                                    List<Map<String, Object>> steps) {
        requireOwned(businessId, serviceId);
        if (steps == null || steps.isEmpty()) {
            jdbc.update("DELETE FROM visit_package_steps WHERE package_service_id = ?", serviceId);
            jdbc.update("DELETE FROM visit_packages WHERE service_id = ?", serviceId);
            return null;
        }
        if (steps.size() > MAX_STEPS) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A package has at most " + MAX_STEPS + " steps");
        }
        int party = maxPartySize == null ? 1 : maxPartySize;
        if (party < 1 || party > MAX_PARTY) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "maxPartySize must be between 1 and " + MAX_PARTY);
        }
        Boolean isClass = jdbc.queryForObject("SELECT COALESCE(is_class, false) FROM services WHERE id = ?",
                Boolean.class, serviceId);
        if (Boolean.TRUE.equals(isClass)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A group class cannot be a package");
        }
        List<Object[]> rows = new ArrayList<>();
        Set<Long> seen = new HashSet<>();
        int pos = 0;
        for (Map<String, Object> st : steps) {
            Long stepService = IdRefs.toId(publicIds, PublicIdKind.SERVICE, st.get("serviceId"));
            if (stepService == null) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Every step needs a service");
            }
            if (stepService == serviceId) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A package cannot contain itself");
            }
            requireStepService(businessId, stepService);
            Long staff = IdRefs.toId(publicIds, PublicIdKind.STAFF, st.get("staffId"));
            if (staff != null) {
                Integer ok = jdbc.queryForObject(
                        "SELECT COUNT(*) FROM service_staff_assignments a JOIN staff s ON s.id = a.staff_id "
                        + "WHERE a.service_id = ? AND a.staff_id = ? AND s.business_id = ?",
                        Integer.class, stepService, staff, businessId);
                if (ok == null || ok == 0) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                            "That specialist does not perform the step's service");
                }
            }
            boolean parallel = pos > 0 && Boolean.TRUE.equals(st.get("parallel"));
            int gap = requireGap(st.get("gapAfterMinutes"));
            rows.add(new Object[] {serviceId, pos, stepService, staff, parallel, gap});
            seen.add(stepService);
            pos++;
        }
        jdbc.update("DELETE FROM visit_package_steps WHERE package_service_id = ?", serviceId);
        jdbc.update("INSERT INTO visit_packages (service_id, max_party_size) VALUES (?, ?) "
                + "ON CONFLICT (service_id) DO UPDATE SET max_party_size = EXCLUDED.max_party_size", serviceId, party);
        for (Object[] r : rows) {
            jdbc.update("INSERT INTO visit_package_steps (package_service_id, position, step_service_id, staff_id, "
                    + "parallel, gap_after_minutes) VALUES (?, ?, ?, ?, ?, ?)", r);
        }
        return describe(serviceId, party);
    }

    /**
     * salon-hub's combo form ({@code serviceType COMBO} with {@code comboServiceIds} and {@code timeBetweenMinutes}
     * on the ordinary service create / update): the services in order and the minutes to wait after each one
     * ({@code gaps[i]} after step i; missing = 0). A step that keeps its service at the same position keeps its
     * specialist and parallel flag, and the party size is kept, so the business app's richer package settings
     * survive a save from the hub. {@code serviceIds} null = leave the steps alone; empty = no longer a combo.
     */
    @Transactional
    public void saveFromServiceForm(long businessId, long serviceId, List<Long> serviceIds, List<Integer> gaps) {
        if (serviceIds == null) return;
        List<Map<String, Object>> old = jdbc.queryForList(
                "SELECT position, step_service_id, staff_id, parallel FROM visit_package_steps "
                + "WHERE package_service_id = ? ORDER BY position", serviceId);
        List<Integer> party = jdbc.queryForList("SELECT max_party_size FROM visit_packages WHERE service_id = ?",
                Integer.class, serviceId);
        List<Map<String, Object>> steps = new ArrayList<>();
        for (int i = 0; i < serviceIds.size(); i++) {
            Long sid = serviceIds.get(i);
            Map<String, Object> st = new LinkedHashMap<>();
            st.put("serviceId", sid);
            if (i < old.size() && sid != null
                    && ((Number) old.get(i).get("step_service_id")).longValue() == sid) {
                st.put("staffId", old.get(i).get("staff_id") instanceof Number n ? n.longValue() : null);
                st.put("parallel", old.get(i).get("parallel"));
            }
            Integer gap = gaps != null && i < gaps.size() ? gaps.get(i) : null;
            st.put("gapAfterMinutes", i == serviceIds.size() - 1 || gap == null ? 0 : gap);
            steps.add(st);
        }
        save(businessId, serviceId, party.isEmpty() ? null : party.get(0), steps);
    }

    /**
     * salon-hub's {@code GET /services/{id}/combo-items}: one row per step, in order, with the wait after it.
     * Empty when the service is not a combo.
     */
    public List<Map<String, Object>> comboItems(long serviceId) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT st.id, st.position, st.step_service_id, st.gap_after_minutes, sv.name "
                + "FROM visit_package_steps st JOIN services sv ON sv.id = st.step_service_id "
                + "WHERE st.package_service_id = ? ORDER BY st.position", serviceId);
        List<Map<String, Object>> out = new ArrayList<>();
        if (rows.isEmpty()) return out;
        List<Long> ids = new ArrayList<>();
        for (Map<String, Object> r : rows) ids.add(((Number) r.get("step_service_id")).longValue());
        Map<Long, UUID> pub = publicIds.toPublicAll(PublicIdKind.SERVICE, ids);
        UUID combo = publicIds.toPublic(PublicIdKind.SERVICE, serviceId);
        for (Map<String, Object> r : rows) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", ((Number) r.get("id")).longValue());
            m.put("comboServiceId", combo);
            m.put("serviceId", pub.get(((Number) r.get("step_service_id")).longValue()));
            m.put("serviceName", r.get("name"));
            m.put("displayOrder", ((Number) r.get("position")).intValue());
            m.put("timeBetweenMinutes", gapOf(r.get("gap_after_minutes")));
            out.add(m);
        }
        return out;
    }

    static int gapOf(Object raw) {
        return raw instanceof Number n ? Math.max(0, n.intValue()) : 0;
    }

    static int requireGap(Object raw) {
        if (raw == null) return 0;
        int g;
        if (raw instanceof Number n) {
            g = n.intValue();
        } else {
            try {
                g = Integer.parseInt(String.valueOf(raw).trim());
            } catch (NumberFormatException e) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "gapAfterMinutes must be a whole number");
            }
        }
        if (g < 0 || g > MAX_GAP) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "gapAfterMinutes must be between 0 and " + MAX_GAP);
        }
        return g;
    }

    private void requireOwned(long businessId, long serviceId) {
        List<Long> owner = jdbc.queryForList("SELECT business_id FROM services WHERE id = ?", Long.class, serviceId);
        if (owner.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No such service");
        if (owner.get(0) == null || owner.get(0) != businessId) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "That service belongs to another salon");
        }
    }

    private void requireStepService(long businessId, long stepService) {
        List<Map<String, Object>> r = jdbc.queryForList(
                "SELECT business_id, COALESCE(is_active, true) AS active, COALESCE(is_class, false) AS cls, "
                + "EXISTS (SELECT 1 FROM visit_packages p WHERE p.service_id = services.id) AS pkg "
                + "FROM services WHERE id = ?", stepService);
        if (r.isEmpty() || ((Number) r.get(0).get("business_id")).longValue() != businessId
                || Boolean.FALSE.equals(r.get(0).get("active"))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A step uses a service this salon does not offer");
        }
        if (Boolean.TRUE.equals(r.get(0).get("cls")) || Boolean.TRUE.equals(r.get(0).get("pkg"))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "A step cannot be a group class or another package");
        }
    }
}
