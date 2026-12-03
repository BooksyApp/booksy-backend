package com.booksy.platform.admin;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.jdbc.core.JdbcTemplate;

import com.booksy.platform.readiness.SalonReadiness;

/**
 * LR-17 / PO-5: is this salon really live? The required readiness steps (the same rules as
 * the hub banner) plus the "İlk 100" bar ops checks by hand: at least 5 services, at least 6
 * photos, every active team member has working hours, online booking on, and how many
 * bookings were completed in the last 14 days.
 */
final class SalonLiveCheck {

    static final int MIN_SERVICES = 5;
    static final int MIN_PHOTOS = 6;

    private SalonLiveCheck() {}

    static Map<String, Object> of(JdbcTemplate jdbc, long businessId) {
        Map<String, Object> r = jdbc.queryForMap(
                "SELECT (SELECT l.category_slug FROM business_category_links l WHERE l.business_id = b.id "
                        + "   ORDER BY l.position LIMIT 1) AS category, b.online_booking_enabled, b.suspended_at, "
                        + "(SELECT COUNT(*) FROM services s WHERE s.business_id = b.id AND s.is_active "
                        + "   AND COALESCE(s.is_visible, TRUE)) AS services, "
                        + "(SELECT COUNT(*) FROM staff st WHERE st.business_id = b.id AND st.is_active AND st.visible) AS staff, "
                        + "(SELECT COUNT(*) FROM staff st WHERE st.business_id = b.id AND st.is_active AND st.visible AND EXISTS "
                        + "   (SELECT 1 FROM staff_working_hours h WHERE h.staff_id = st.id AND h.is_working)) AS staff_with_hours, "
                        + "(SELECT COUNT(*) FROM business_hours h WHERE h.business_id = b.id AND h.is_enabled) AS hours, "
                        + "(SELECT COUNT(*) FROM business_photos p WHERE p.business_id = b.id) AS photos, "
                        + "(SELECT COUNT(*) FROM appointments a WHERE a.business_id = b.id AND a.status = 'COMPLETED' "
                        + "   AND a.appointment_date >= CURRENT_DATE - 14) AS completed_14d "
                        + "FROM businesses b WHERE b.id = ?",
                businessId);
        long services = num(r.get("services"));
        long staff = num(r.get("staff"));
        long staffWithHours = num(r.get("staff_with_hours"));
        long photos = num(r.get("photos"));
        boolean online = Boolean.TRUE.equals(r.get("online_booking_enabled"));
        return build(SalonReadiness.missingRequired(services, staff, num(r.get("hours")), online,
                        (String) r.get("category")),
                r.get("suspended_at") != null, services, photos, staff, staffWithHours, online,
                num(r.get("completed_14d")));
    }

    static Map<String, Object> build(List<String> missingRequired, boolean suspended, long services, long photos,
                                     long staff, long staffWithHours, boolean online, long completed14d) {
        List<String> missing = new ArrayList<>(missingRequired);
        if (suspended) missing.add("suspended");
        List<Map<String, Object>> checks = new ArrayList<>();
        checks.add(check("services", "Services", services, MIN_SERVICES, services >= MIN_SERVICES));
        checks.add(check("photos", "Photos", photos, MIN_PHOTOS, photos >= MIN_PHOTOS));
        checks.add(check("staffHours", "Team with working hours", staffWithHours, staff,
                staff > 0 && staffWithHours == staff));
        checks.add(check("onlineBooking", "Online booking", online ? 1 : 0, 1, online));
        checks.add(check("completed14d", "Completed bookings, last 14 days", completed14d, null, null));
        boolean bookable = missing.isEmpty();
        boolean live = bookable && checks.stream().allMatch(c -> !Boolean.FALSE.equals(c.get("ok")));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("bookable", bookable);
        out.put("live", live);
        out.put("missing", missing);
        out.put("checks", checks);
        return out;
    }

    private static Map<String, Object> check(String key, String label, long value, Long target, Boolean ok) {
        Map<String, Object> c = new LinkedHashMap<>();
        c.put("key", key);
        c.put("label", label);
        c.put("value", value);
        c.put("target", target);
        c.put("ok", ok);
        return c;
    }

    private static Map<String, Object> check(String key, String label, long value, long target, boolean ok) {
        return check(key, label, value, Long.valueOf(target), Boolean.valueOf(ok));
    }

    private static long num(Object o) {
        return o instanceof Number n ? n.longValue() : 0L;
    }
}
