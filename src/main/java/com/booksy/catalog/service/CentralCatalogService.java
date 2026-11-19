package com.booksy.catalog.service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.catalog.dto.CentralPushRequest;

/**
 * FG-W5-10: one-way push of services (name, duration, price, category) from one of the
 * owner's salons to the others. Preview and apply share one plan, so the preview is exactly
 * what apply does. A salon that overrode a price locally keeps its price unless the push
 * locks it. Targets are only the caller's own salons; the source must be one of them too.
 */
@Service
public class CentralCatalogService {

    private final JdbcTemplate jdbc;

    public CentralCatalogService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional(readOnly = true)
    public List<Map<String, Object>> preview(long ownerUserId, long sourceId, CentralPushRequest req) {
        return plan(ownerUserId, sourceId, req).rows;
    }

    @Transactional
    public List<Map<String, Object>> apply(long ownerUserId, long sourceId, CentralPushRequest req) {
        Plan plan = plan(ownerUserId, sourceId, req);
        for (Plan.Svc s : plan.services) {
            jdbc.update("UPDATE services SET central_link_id = ?, central_price_locked = ?, central_pushed_price = price, updated_at = NOW() WHERE id = ?",
                    s.linkId, req.lockPrice(), s.id);
        }
        Map<String, Long> createdCategories = new HashMap<>();
        for (Plan.Row r : plan.writes) {
            Long categoryId = r.categoryId;
            if (r.categoryToCreate != null) {
                String key = r.targetId + "|" + r.categoryToCreate.toLowerCase();
                categoryId = createdCategories.computeIfAbsent(key, k -> jdbc.queryForObject(
                        "INSERT INTO categories (business_id, name, created_at) VALUES (?, ?, NOW()) RETURNING id",
                        Long.class, r.targetId, r.categoryToCreate));
            }
            if ("CREATE".equals(r.action)) {
                jdbc.update(
                        "INSERT INTO services (business_id, category_id, name, description, duration, price, price_type, service_type, color, "
                                + "is_active, is_visible, central_link_id, central_price_locked, central_pushed_price, created_at, updated_at) "
                                + "SELECT ?, ?, name, description, duration, ?, price_type, service_type, color, TRUE, is_visible, ?, ?, ?, NOW(), NOW() "
                                + "FROM services WHERE id = ?",
                        r.targetId, categoryId, r.newPrice, r.linkId, req.lockPrice(), r.srcPrice, r.serviceId);
            } else if ("UPDATE".equals(r.action)) {
                jdbc.update(
                        "UPDATE services SET name = ?, duration = ?, category_id = COALESCE(?, category_id), price = ?, "
                                + "central_price_locked = ?, central_pushed_price = ?, updated_at = NOW() WHERE id = ?",
                        r.newName, r.newDuration, categoryId, r.newPrice, req.lockPrice(), r.srcPrice, r.targetServiceId);
            }
        }
        return plan.rows;
    }

    private Plan plan(long ownerUserId, long sourceId, CentralPushRequest req) {
        Integer owned = jdbc.queryForObject("SELECT COUNT(*) FROM businesses WHERE id = ? AND owner_id = ?", Integer.class, sourceId, ownerUserId);
        if (owned == null || owned == 0) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Salon not found");
        if (req.serviceIds() == null || req.serviceIds().isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "No services chosen");
        }
        List<Map<String, Object>> targets = req.targetBusinessIds() == null || req.targetBusinessIds().isEmpty() ? List.of()
                : jdbc.queryForList("SELECT id, public_id FROM businesses WHERE owner_id = ? AND id <> ? AND public_id IN ("
                        + marks(req.targetBusinessIds().size()) + ") ORDER BY id",
                        args(List.of(ownerUserId, sourceId), req.targetBusinessIds()));
        List<Map<String, Object>> sources = jdbc.queryForList(
                "SELECT s.id, s.public_id, s.name, s.duration, s.price, s.central_link_id, c.name AS category_name "
                        + "FROM services s LEFT JOIN categories c ON c.id = s.category_id AND c.business_id = s.business_id "
                        + "WHERE s.business_id = ? AND s.public_id IN (" + marks(req.serviceIds().size()) + ") ORDER BY s.id",
                args(List.of(sourceId), req.serviceIds()));

        // A price chosen per salon and service. A locked push has one price everywhere, so it takes none.
        Map<String, BigDecimal> overrides = new HashMap<>();
        if (req.overrides() != null && !req.overrides().isEmpty()) {
            if (req.lockPrice()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A locked price cannot be overridden per salon");
            }
            for (CentralPushRequest.PriceOverride o : req.overrides()) {
                if (o == null || o.serviceId() == null || o.targetBusinessId() == null || o.price() == null
                        || o.price().signum() < 0 || o.price().compareTo(new BigDecimal("1000000")) > 0) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid price override");
                }
                overrides.put(o.serviceId() + "|" + o.targetBusinessId(), o.price());
            }
        }

        Plan plan = new Plan();
        for (Map<String, Object> s : sources) {
            Plan.Svc svc = new Plan.Svc();
            svc.publicId = String.valueOf(s.get("public_id"));
            svc.id = ((Number) s.get("id")).longValue();
            svc.name = (String) s.get("name");
            svc.duration = ((Number) s.get("duration")).intValue();
            svc.price = nz((BigDecimal) s.get("price"));
            svc.categoryName = (String) s.get("category_name");
            svc.linkId = (UUID) s.get("central_link_id");
            if (svc.linkId == null) svc.linkId = UUID.randomUUID();
            plan.services.add(svc);
        }
        for (Plan.Svc svc : plan.services) {
            for (Map<String, Object> t : targets) {
                long targetId = ((Number) t.get("id")).longValue();
                BigDecimal override = overrides.get(svc.publicId + "|" + t.get("public_id"));
                Plan.Row row = planOne(svc, targetId, req.lockPrice(), override == null ? null : override.setScale(2, java.math.RoundingMode.HALF_UP));
                plan.rows.add(row.toMap());
                if (!"UNCHANGED".equals(row.action) && !"BLOCKED".equals(row.action)) plan.writes.add(row);
            }
        }
        return plan;
    }

    private Plan.Row planOne(Plan.Svc svc, long targetId, boolean lockPrice, BigDecimal override) {
        Map<String, Object> tgt = svc.linkId == null ? null : firstOrNull(jdbc.queryForList(
                "SELECT id, name, duration, price, category_id, central_pushed_price, central_price_locked FROM services "
                        + "WHERE business_id = ? AND central_link_id = ?", targetId, svc.linkId));
        Plan.Row r = new Plan.Row();
        r.serviceId = svc.id;
        r.targetId = targetId;
        r.serviceName = svc.name;
        r.srcPrice = svc.price;
        r.newPrice = svc.price;
        r.newName = svc.name;
        r.newDuration = svc.duration;
        r.linkId = svc.linkId;
        r.categoryName = svc.categoryName;

        // Category: matched by name in the target; created there when the target has none.
        if (svc.categoryName != null && !svc.categoryName.isBlank()) {
            List<Map<String, Object>> cats = jdbc.queryForList(
                    "SELECT id FROM categories WHERE business_id = ? AND lower(name) = lower(?) ORDER BY id LIMIT 1", targetId, svc.categoryName);
            if (!cats.isEmpty()) r.categoryId = ((Number) cats.get(0).get("id")).longValue();
            else r.categoryToCreate = svc.categoryName;
        }

        if (tgt == null) {
            r.priceAction = override != null ? "OVERRIDE" : "SET";
            if (override != null) r.newPrice = override;
            r.currentPrice = null;
            if (nameTaken(targetId, svc.name, null)) {
                r.action = "BLOCKED";
                r.reason = "NAME_TAKEN";
            } else {
                r.action = "CREATE";
            }
            return r;
        }

        r.targetServiceId = ((Number) tgt.get("id")).longValue();
        BigDecimal current = nz((BigDecimal) tgt.get("price"));
        BigDecimal pushed = (BigDecimal) tgt.get("central_pushed_price");
        boolean overridden = pushed != null && current.compareTo(pushed) != 0;
        r.currentPrice = current;
        r.overridden = overridden;
        r.priceAction = (lockPrice || !overridden) ? "SET" : "KEEP_LOCAL";
        r.newPrice = "SET".equals(r.priceAction) ? svc.price : current;
        if (override != null) {
            r.priceAction = "OVERRIDE";
            r.newPrice = override;
        }

        Long targetCategory = tgt.get("category_id") == null ? null : ((Number) tgt.get("category_id")).longValue();
        boolean categoryChanged = r.categoryToCreate != null || (r.categoryId != null && !Objects.equals(r.categoryId, targetCategory));
        boolean changed = !svc.name.equals(tgt.get("name"))
                || ((Number) tgt.get("duration")).intValue() != svc.duration
                || categoryChanged
                || current.compareTo(r.newPrice) != 0
                || !Boolean.valueOf(lockPrice).equals(tgt.get("central_price_locked"))
                || pushed == null || pushed.compareTo(svc.price) != 0;
        if (!changed) {
            r.action = "UNCHANGED";
            return r;
        }
        if (!svc.name.equals(tgt.get("name")) && nameTaken(targetId, svc.name, r.targetServiceId)) {
            r.action = "BLOCKED";
            r.reason = "NAME_TAKEN";
            return r;
        }
        r.action = "UPDATE";
        return r;
    }

    private boolean nameTaken(long targetId, String name, Long exceptServiceId) {
        Integer clash = jdbc.queryForObject(
                "SELECT COUNT(*) FROM services WHERE business_id = ? AND lower(name) = lower(?) AND id <> ?",
                Integer.class, targetId, name, exceptServiceId == null ? -1L : exceptServiceId);
        return clash != null && clash > 0;
    }

    private static Map<String, Object> firstOrNull(List<Map<String, Object>> rows) {
        return rows.isEmpty() ? null : rows.get(0);
    }

    private static BigDecimal nz(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }

    private static String marks(int n) {
        return String.join(",", java.util.Collections.nCopies(n, "?"));
    }

    private static Object[] args(List<?> head, List<UUID> ids) {
        List<Object> out = new ArrayList<>(head);
        out.addAll(ids);
        return out.toArray();
    }

    /** One planned push: the services of the source, and what happens at each target. */
    static final class Plan {
        final List<Svc> services = new ArrayList<>();
        final List<Map<String, Object>> rows = new ArrayList<>();
        final List<Row> writes = new ArrayList<>();

        static final class Svc {
            String publicId;
            long id;
            String name;
            int duration;
            BigDecimal price;
            String categoryName;
            UUID linkId;
        }

        static final class Row {
            long serviceId;
            long targetId;
            Long targetServiceId;
            String action;
            String reason;
            String priceAction;
            boolean overridden;
            BigDecimal srcPrice;
            BigDecimal newPrice;
            BigDecimal currentPrice;
            String newName;
            int newDuration;
            UUID linkId;
            String serviceName;
            String categoryName;
            Long categoryId;
            String categoryToCreate;

            /** Internal ids; the controller flips serviceId and targetBusinessId to public UUIDs. */
            Map<String, Object> toMap() {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("serviceId", serviceId);
                m.put("targetBusinessId", targetId);
                m.put("serviceName", serviceName);
                m.put("action", action);
                m.put("reason", reason);
                m.put("priceAction", priceAction);
                m.put("overridden", overridden);
                m.put("currentPrice", currentPrice);
                m.put("newPrice", newPrice);
                m.put("newDuration", newDuration);
                m.put("categoryName", categoryName);
                m.put("categoryToCreate", categoryToCreate != null);
                return m;
            }
        }
    }
}
