package com.booksy.platform.ops;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/** Back-office salon readiness: one query for any number of salons (max 100), no N+1. */
@Service
@RequiredArgsConstructor
public class SalonReadinessService {

    static final int MAX_IDS = 100;

    private final JdbcTemplate jdbc;

    public Map<String, Object> one(long businessId) {
        List<Map<String, Object>> r = many(List.of(businessId));
        if (r.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Business not found");
        return r.get(0);
    }

    /** Unknown ids are skipped; the order of the request is kept. */
    public List<Map<String, Object>> many(List<Long> ids) {
        Set<Long> unique = new LinkedHashSet<>(ids);
        if (unique.isEmpty()) return List.of();
        if (unique.size() > MAX_IDS) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "At most " + MAX_IDS + " ids");
        }
        String in = String.join(",", java.util.Collections.nCopies(unique.size(), "?"));
        List<ReadinessRules.Facts> facts = jdbc.query(
                "SELECT b.id, b.approval_status, b.status, b.suspended_at IS NOT NULL AS suspended, "
                        + "COALESCE(b.online_booking_enabled, FALSE) AS online, "
                        + "COALESCE((SELECT l.category_slug FROM business_category_links l WHERE l.business_id = b.id "
                        + "   ORDER BY l.position LIMIT 1), b.category) AS category, "
                        + "(SELECT COUNT(*) FROM services s WHERE s.business_id = b.id AND s.is_active "
                        + "   AND COALESCE(s.is_visible, TRUE) AND s.duration > 0 "
                        + "   AND (s.price IS NOT NULL OR COALESCE(s.price_type, 'FIXED') <> 'FIXED')) AS services, "
                        + "(SELECT COUNT(*) FROM business_hours h WHERE h.business_id = b.id AND h.is_enabled) AS hours, "
                        + "(SELECT COUNT(*) FROM staff st WHERE st.business_id = b.id AND st.is_active AND st.visible) AS staff, "
                        + "(SELECT COUNT(*) FROM staff st WHERE st.business_id = b.id AND st.is_active AND st.visible "
                        + "   AND EXISTS (SELECT 1 FROM staff_working_hours h WHERE h.staff_id = st.id AND h.is_working)) "
                        + "   AS staff_with_hours, "
                        + "(SELECT COUNT(*) FROM business_photos p WHERE p.business_id = b.id) AS photos, "
                        + "(b.cover_image_url IS NOT NULL AND b.cover_image_url <> '') AS has_cover, "
                        + "b.address, (b.latitude IS NOT NULL AND b.longitude IS NOT NULL) AS has_pin "
                        + "FROM businesses b WHERE b.id IN (" + in + ")",
                (rs, i) -> new ReadinessRules.Facts(rs.getLong("id"), rs.getString("approval_status"),
                        rs.getString("status"), rs.getBoolean("suspended"), rs.getBoolean("online"),
                        rs.getString("category"), rs.getLong("services"), rs.getLong("hours"), rs.getLong("staff"),
                        rs.getLong("staff_with_hours"), rs.getLong("photos"), rs.getBoolean("has_cover"),
                        rs.getString("address"), rs.getBoolean("has_pin")),
                unique.toArray());
        java.util.Map<Long, ReadinessRules.Facts> byId = new java.util.HashMap<>();
        for (ReadinessRules.Facts f : facts) byId.put(f.businessId(), f);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Long id : unique) {
            ReadinessRules.Facts f = byId.get(id);
            if (f != null) out.add(strip(ReadinessRules.evaluate(f)));
        }
        return out;
    }

    /** The internal "blocking" flag is not part of the public shape. */
    @SuppressWarnings("unchecked")
    private static Map<String, Object> strip(Map<String, Object> r) {
        for (Map<String, Object> c : (List<Map<String, Object>>) r.get("checks")) c.remove("blocking");
        return r;
    }
}
