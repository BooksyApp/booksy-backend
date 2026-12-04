package com.booksy.platform.admin;

import java.math.BigDecimal;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.platform.identity.IdentityNormalizer;
import com.booksy.platform.storage.ImageStorage;
import com.booksy.platform.web.CodedStatusException;

/**
 * Run a salon from the admin console: services, team, opening hours, gallery.
 *
 * Plain JdbcTemplate on purpose (same as {@link PlatformSupportService}): the platform
 * package may not reach into the catalog / staff / hours modules' internals. Every write
 * is tenant-checked against the business id in the path and audited with before -> after.
 * Uploading photos is not here; the admin can remove or pick a cover, the salon uploads.
 */
@Service
@RequiredArgsConstructor
public class AdminSalonManageService {

    private static final List<String> DAYS =
            List.of("MONDAY", "TUESDAY", "WEDNESDAY", "THURSDAY", "FRIDAY", "SATURDAY", "SUNDAY");
    private static final DateTimeFormatter HHMM = DateTimeFormatter.ofPattern("HH:mm");

    private final JdbcTemplate jdbc;
    private final PlatformAdminService admin;

    // ----- services -----

    private static final String SERVICE_SELECT =
            "SELECT s.id, s.name, s.description, c.name AS category, s.price, s.duration, s.is_active "
            + "FROM services s LEFT JOIN categories c ON c.id = s.category_id ";

    public List<Map<String, Object>> services(long businessId) {
        requireBusiness(businessId);
        return jdbc.query(SERVICE_SELECT + "WHERE s.business_id = ? ORDER BY s.name, s.id",
                (rs, i) -> serviceRow(rs), businessId);
    }

    @Transactional
    public Map<String, Object> createService(String actor, long businessId, Map<String, Object> body) {
        requireBusiness(businessId);
        String name = validName(body.get("name"), true);
        BigDecimal price = validPrice(body.get("price"), true);
        int duration = validDuration(body.get("durationMinutes"), true);
        Long categoryId = body.get("category") == null ? null : categoryId(businessId, str(body.get("category")));
        String description = body.get("description") == null ? null : str(body.get("description"));
        boolean active = !Boolean.FALSE.equals(parseBool(body.get("active")));
        Long id = jdbc.queryForObject(
                "INSERT INTO services (business_id, category_id, name, description, duration, price, is_active, "
                + "created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, now(), now()) RETURNING id",
                Long.class, businessId, categoryId, name, description, duration, price, active);
        admin.audit(actor, "service.create", "business", String.valueOf(businessId),
                "service " + id + ": " + name + " " + price + " / " + duration + " min");
        return serviceById(businessId, id);
    }

    @Transactional
    public Map<String, Object> updateService(String actor, long businessId, long serviceId, Map<String, Object> body) {
        Map<String, Object> before = serviceById(businessId, serviceId);
        List<String> sets = new ArrayList<>();
        List<Object> args = new ArrayList<>();
        StringBuilder changed = new StringBuilder();
        if (body.containsKey("name")) {
            String v = validName(body.get("name"), true);
            sets.add("name = ?"); args.add(v); change(changed, "name", before.get("name"), v);
        }
        if (body.containsKey("price")) {
            BigDecimal v = validPrice(body.get("price"), true);
            sets.add("price = ?"); args.add(v); change(changed, "price", before.get("price"), v);
        }
        if (body.containsKey("durationMinutes")) {
            int v = validDuration(body.get("durationMinutes"), true);
            sets.add("duration = ?"); args.add(v); change(changed, "durationMinutes", before.get("durationMinutes"), v);
        }
        if (body.containsKey("description")) {
            String v = body.get("description") == null ? null : str(body.get("description"));
            sets.add("description = ?"); args.add(v); change(changed, "description", before.get("description"), v);
        }
        if (body.containsKey("category")) {
            String v = body.get("category") == null ? null : str(body.get("category"));
            sets.add("category_id = ?"); args.add(v == null ? null : categoryId(businessId, v));
            change(changed, "category", before.get("category"), v);
        }
        if (body.containsKey("active")) {
            Boolean v = parseBool(body.get("active"));
            if (v == null) throw bad("active must be true or false");
            sets.add("is_active = ?"); args.add(v); change(changed, "active", before.get("active"), v);
        }
        if (sets.isEmpty()) throw bad("Nothing editable was sent");
        args.add(serviceId);
        jdbc.update("UPDATE services SET " + String.join(", ", sets) + ", updated_at = now() WHERE id = ?",
                args.toArray());
        admin.audit(actor, "service.update", "business", String.valueOf(businessId),
                "service " + serviceId + " " + changed);
        return serviceById(businessId, serviceId);
    }

    /** Hard delete only when nothing refers to the service; otherwise it is switched off. */
    @Transactional
    public Map<String, Object> deleteService(String actor, long businessId, long serviceId) {
        Map<String, Object> before = serviceById(businessId, serviceId);
        boolean used = exists("SELECT 1 FROM appointments WHERE service_id = ?", serviceId)
                || exists("SELECT 1 FROM visit_package_steps WHERE step_service_id = ?", serviceId);
        Map<String, Object> out = new LinkedHashMap<>();
        if (used) {
            jdbc.update("UPDATE services SET is_active = false, updated_at = now() WHERE id = ?", serviceId);
            admin.audit(actor, "service.deactivate", "business", String.valueOf(businessId),
                    "service " + serviceId + " " + before.get("name") + " has bookings: active -> false");
            out.put("deleted", false);
            out.put("deactivated", true);
            out.put("message", "Bu xidmətə rezervasiyalar bağlıdır, silinmədi, deaktiv edildi");
        } else {
            jdbc.update("DELETE FROM service_staff_assignments WHERE service_id = ?", serviceId);
            jdbc.update("DELETE FROM services WHERE id = ?", serviceId);
            admin.audit(actor, "service.delete", "business", String.valueOf(businessId),
                    "service " + serviceId + " " + before.get("name") + " " + before.get("price"));
            out.put("deleted", true);
            out.put("deactivated", false);
        }
        return out;
    }

    // ----- staff -----

    private static final String STAFF_SELECT =
            "SELECT id, name, position, bio, email, phone, COALESCE(is_active, true) AS active, visible FROM staff ";

    public List<Map<String, Object>> staff(long businessId) {
        requireBusiness(businessId);
        List<Map<String, Object>> rows = jdbc.query(STAFF_SELECT + "WHERE business_id = ? ORDER BY name, id",
                (rs, i) -> staffRow(rs), businessId);
        for (Map<String, Object> r : rows) r.put("serviceIds", serviceIdsOf((Long) r.get("id")));
        return rows;
    }

    @Transactional
    public Map<String, Object> createStaff(String actor, long businessId, Map<String, Object> body) {
        requireBusiness(businessId);
        String name = validName(body.get("name"), true);
        String email = IdentityNormalizer.email(strOrNull(body.get("email")));
        String phone = IdentityNormalizer.phone(strOrNull(body.get("phone")));
        requireUniqueContact(businessId, email, phone, null);
        boolean active = !Boolean.FALSE.equals(parseBool(body.get("active")));
        boolean visible = !Boolean.FALSE.equals(parseBool(body.get("visible")));
        Long id = jdbc.queryForObject(
                "INSERT INTO staff (business_id, name, position, bio, email, phone, is_active, visible, role, "
                + "created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'STAFF', now(), now()) RETURNING id",
                Long.class, businessId, name, strOrNull(body.get("position")), strOrNull(body.get("bio")),
                email, phone, active, visible);
        admin.audit(actor, "staff.create", "business", String.valueOf(businessId), "staff " + id + ": " + name);
        return staffById(businessId, id);
    }

    @Transactional
    public Map<String, Object> updateStaff(String actor, long businessId, long staffId, Map<String, Object> body) {
        Map<String, Object> before = staffById(businessId, staffId);
        List<String> sets = new ArrayList<>();
        List<Object> args = new ArrayList<>();
        StringBuilder changed = new StringBuilder();
        if (body.containsKey("name")) {
            String v = validName(body.get("name"), true);
            sets.add("name = ?"); args.add(v); change(changed, "name", before.get("name"), v);
        }
        if (body.containsKey("position")) {
            String v = strOrNull(body.get("position"));
            sets.add("position = ?"); args.add(v); change(changed, "position", before.get("position"), v);
        }
        if (body.containsKey("bio")) {
            String v = strOrNull(body.get("bio"));
            sets.add("bio = ?"); args.add(v); change(changed, "bio", before.get("bio"), v);
        }
        String email = null;
        String phone = null;
        if (body.containsKey("email")) {
            email = IdentityNormalizer.email(strOrNull(body.get("email")));
            sets.add("email = ?"); args.add(email); change(changed, "email", before.get("email"), email);
        }
        if (body.containsKey("phone")) {
            phone = IdentityNormalizer.phone(strOrNull(body.get("phone")));
            sets.add("phone = ?"); args.add(phone); change(changed, "phone", before.get("phone"), phone);
        }
        Boolean active = body.containsKey("active") ? parseBool(body.get("active")) : null;
        if (body.containsKey("active")) {
            if (active == null) throw bad("active must be true or false");
            sets.add("is_active = ?"); args.add(active); change(changed, "active", before.get("active"), active);
        }
        if (body.containsKey("visible")) {
            Boolean v = parseBool(body.get("visible"));
            if (v == null) throw bad("visible must be true or false");
            sets.add("visible = ?"); args.add(v); change(changed, "visible", before.get("visible"), v);
        }
        if (sets.isEmpty()) throw bad("Nothing editable was sent");
        // The uniqueness rule is about active members, so re-check whenever contact or activity changes.
        boolean reactivating = Boolean.TRUE.equals(active);
        if (body.containsKey("email") || body.containsKey("phone") || reactivating) {
            requireUniqueContact(businessId,
                    body.containsKey("email") ? email : (String) before.get("email"),
                    body.containsKey("phone") ? phone : (String) before.get("phone"), staffId);
        }
        args.add(staffId);
        jdbc.update("UPDATE staff SET " + String.join(", ", sets) + ", updated_at = now() WHERE id = ?", args.toArray());
        admin.audit(actor, "staff.update", "business", String.valueOf(businessId), "staff " + staffId + " " + changed);
        return staffById(businessId, staffId);
    }

    /** Deactivation, never a row delete: bookings, commissions and payroll point at the member. */
    @Transactional
    public Map<String, Object> deactivateStaff(String actor, long businessId, long staffId) {
        Map<String, Object> before = staffById(businessId, staffId);
        jdbc.update("UPDATE staff SET is_active = false, updated_at = now() WHERE id = ?", staffId);
        admin.audit(actor, "staff.deactivate", "business", String.valueOf(businessId),
                "staff " + staffId + " " + before.get("name") + ": active " + before.get("active") + " -> false");
        return staffById(businessId, staffId);
    }

    @Transactional
    public Map<String, Object> setStaffServices(String actor, long businessId, long staffId, Set<Long> serviceIds) {
        staffById(businessId, staffId);
        if (!serviceIds.isEmpty()) {
            Integer own = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM services WHERE business_id = ? AND id IN ("
                    + String.join(",", java.util.Collections.nCopies(serviceIds.size(), "?")) + ")",
                    Integer.class, concat(businessId, serviceIds));
            if (own == null || own != serviceIds.size()) {
                throw bad("Yalnız bu salonun xidmətlərini seçmək olar");
            }
        }
        List<Long> previous = serviceIdsOf(staffId);
        jdbc.update("DELETE FROM service_staff_assignments WHERE staff_id = ?", staffId);
        for (Long sid : serviceIds) {
            jdbc.update("INSERT INTO service_staff_assignments (service_id, staff_id) VALUES (?, ?) "
                    + "ON CONFLICT (service_id, staff_id) DO NOTHING", sid, staffId);
        }
        admin.audit(actor, "staff.services", "business", String.valueOf(businessId),
                "staff " + staffId + " services " + previous + " -> " + serviceIds);
        return staffById(businessId, staffId);
    }

    // ----- hours -----

    public List<Map<String, Object>> hours(long businessId) {
        requireBusiness(businessId);
        Map<String, Map<String, Object>> byDay = new LinkedHashMap<>();
        jdbc.query("SELECT day_of_week, start_time, end_time, COALESCE(is_enabled, false) AS is_enabled "
                + "FROM business_hours WHERE business_id = ?", rs -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("dayOfWeek", rs.getString(1).toUpperCase());
            m.put("isOpen", rs.getBoolean(4));
            java.sql.Time open = rs.getTime(2);
            java.sql.Time close = rs.getTime(3);
            m.put("openTime", open == null ? null : open.toLocalTime().format(HHMM));
            m.put("closeTime", close == null ? null : close.toLocalTime().format(HHMM));
            byDay.put(rs.getString(1).toUpperCase(), m);
        }, businessId);
        List<Map<String, Object>> out = new ArrayList<>();
        for (String day : DAYS) {
            out.add(byDay.getOrDefault(day, row(day, false, null, null)));
        }
        return out;
    }

    @Transactional
    public List<Map<String, Object>> setHours(String actor, long businessId, List<Map<String, Object>> rows) {
        requireBusiness(businessId);
        Map<String, Object[]> parsed = new LinkedHashMap<>();
        for (Map<String, Object> r : rows == null ? List.<Map<String, Object>>of() : rows) {
            String day = r.get("dayOfWeek") == null ? "" : String.valueOf(r.get("dayOfWeek")).trim().toUpperCase();
            if (!DAYS.contains(day)) throw bad("Unknown day: " + day);
            boolean open = Boolean.TRUE.equals(parseBool(r.get("isOpen")));
            LocalTime from = time(r.get("openTime"));
            LocalTime to = time(r.get("closeTime"));
            if (open) {
                if (from == null || to == null) throw bad(day + ": açılış və bağlanış vaxtı lazımdır");
                if (!from.isBefore(to)) throw bad(day + ": açılış bağlanışdan əvvəl olmalıdır");
            }
            parsed.put(day, new Object[] {open, from, to});
        }
        if (parsed.size() != 7) throw bad("All 7 days must be sent");
        List<Map<String, Object>> before = hours(businessId);
        for (var e : parsed.entrySet()) {
            Object[] v = e.getValue();
            jdbc.update("INSERT INTO business_hours (business_id, day_of_week, start_time, end_time, is_enabled, "
                    + "created_at, updated_at) VALUES (?, ?, ?, ?, ?, now(), now()) "
                    + "ON CONFLICT (business_id, day_of_week) DO UPDATE SET start_time = EXCLUDED.start_time, "
                    + "end_time = EXCLUDED.end_time, is_enabled = EXCLUDED.is_enabled, updated_at = now()",
                    businessId, e.getKey(), v[1] == null ? null : java.sql.Time.valueOf((LocalTime) v[1]),
                    v[2] == null ? null : java.sql.Time.valueOf((LocalTime) v[2]), v[0]);
        }
        List<Map<String, Object>> after = hours(businessId);
        admin.audit(actor, "hours.update", "business", String.valueOf(businessId),
                summarize(before) + " -> " + summarize(after));
        return after;
    }

    // ----- photos -----

    public List<Map<String, Object>> photos(long businessId) {
        requireBusiness(businessId);
        String cover = jdbc.query("SELECT cover_image_url FROM businesses WHERE id = ?",
                rs -> rs.next() ? rs.getString(1) : null, businessId);
        return jdbc.query("SELECT id, upload_id, position FROM business_photos WHERE business_id = ? "
                + "ORDER BY position, id", (rs, i) -> photoRow(rs.getLong(1),
                        ImageStorage.urlOf(rs.getObject(2, java.util.UUID.class)), rs.getInt(3), cover), businessId);
    }

    @Transactional
    public void deletePhoto(String actor, long businessId, long photoId) {
        String url = photoUrl(businessId, photoId);
        jdbc.update("DELETE FROM business_photos WHERE id = ? AND business_id = ?", photoId, businessId);
        jdbc.update("UPDATE businesses SET cover_image_url = NULL WHERE id = ? AND cover_image_url = ?",
                businessId, url);
        admin.audit(actor, "photo.delete", "business", String.valueOf(businessId), "photo " + photoId + " " + url);
    }

    @Transactional
    public List<Map<String, Object>> setCover(String actor, long businessId, long photoId) {
        String url = photoUrl(businessId, photoId);
        String previous = jdbc.query("SELECT cover_image_url FROM businesses WHERE id = ?",
                rs -> rs.next() ? rs.getString(1) : null, businessId);
        jdbc.update("UPDATE businesses SET cover_image_url = ? WHERE id = ?", url, businessId);
        admin.audit(actor, "photo.cover", "business", String.valueOf(businessId), previous + " -> " + url);
        return photos(businessId);
    }

    // ----- customers -----

    @Transactional
    public Map<String, Object> updateCustomer(String actor, long userId, Map<String, Object> body) {
        Map<String, Object> before;
        try {
            before = jdbc.queryForMap("SELECT id, first_name, last_name, email, phone FROM users WHERE id = ?", userId);
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "That account does not exist");
        }
        List<String> sets = new ArrayList<>();
        List<Object> args = new ArrayList<>();
        StringBuilder changed = new StringBuilder();
        if (body.containsKey("firstName")) {
            String v = strOrNull(body.get("firstName"));
            if (v == null || v.length() > 100) throw bad("firstName 1-100 simvol olmalıdır");
            sets.add("first_name = ?"); args.add(v); change(changed, "firstName", before.get("first_name"), v);
        }
        if (body.containsKey("lastName")) {
            String v = body.get("lastName") == null ? "" : String.valueOf(body.get("lastName")).trim();
            if (v.length() > 100) throw bad("lastName 100 simvolu keçməməlidir");
            sets.add("last_name = ?"); args.add(v); change(changed, "lastName", before.get("last_name"), v);
        }
        if (body.containsKey("email")) {
            String v = IdentityNormalizer.email(strOrNull(body.get("email")));
            if (v == null || !v.contains("@") || v.length() < 5) throw bad("E-poçt düzgün deyil");
            if (exists("SELECT 1 FROM users WHERE LOWER(email) = ? AND id <> ?", v, userId)) {
                throw IdentityNormalizer.emailTaken();
            }
            sets.add("email = ?"); args.add(v); change(changed, "email", before.get("email"), v);
        }
        if (body.containsKey("phone")) {
            String v = IdentityNormalizer.phone(strOrNull(body.get("phone")));
            if (v != null && exists("SELECT 1 FROM users WHERE phone = ? AND id <> ?", v, userId)) {
                throw IdentityNormalizer.phoneTaken();
            }
            sets.add("phone = ?"); args.add(v); change(changed, "phone", before.get("phone"), v);
        }
        if (sets.isEmpty()) throw bad("Nothing editable was sent");
        args.add(userId);
        try {
            jdbc.update("UPDATE users SET " + String.join(", ", sets) + ", updated_at = now() WHERE id = ?",
                    args.toArray());
        } catch (org.springframework.dao.DuplicateKeyException race) {
            throw body.containsKey("phone") && !body.containsKey("email")
                    ? IdentityNormalizer.phoneTaken() : IdentityNormalizer.emailTaken();
        }
        if (body.containsKey("email")) {
            // Bookings and gift cards are joined to a customer by email (see changeEmail).
            String from = String.valueOf(before.get("email"));
            String to = IdentityNormalizer.email(strOrNull(body.get("email")));
            carryEmail("appointments", "client_email", from, to);
            carryEmail("sales", "client_email", from, to);
            carryEmail("gift_cards", "issued_to_email", from, to);
            carryEmail("waitlist_entries", "client_email", from, to);
        }
        admin.audit(actor, "customer.update", "user", String.valueOf(userId), changed.toString());
        Map<String, Object> out = new LinkedHashMap<>();
        jdbc.queryForMap("SELECT id, first_name, last_name, email, phone FROM users WHERE id = ?", userId)
                .forEach((k, v) -> out.put(camel(k), v));
        return out;
    }

    private void carryEmail(String table, String column, String from, String to) {
        try {
            jdbc.update("UPDATE " + table + " SET " + column + " = ? WHERE LOWER(" + column + ") = LOWER(?)", to, from);
        } catch (Exception ignored) {
            // a missing table must not undo the account change
        }
    }

    // ----- helpers -----

    private void requireBusiness(long businessId) {
        if (!exists("SELECT 1 FROM businesses WHERE id = ?", businessId)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Business not found");
        }
    }

    private boolean exists(String sql, Object... args) {
        return !jdbc.queryForList(sql + " LIMIT 1", args).isEmpty();
    }

    private Map<String, Object> serviceById(long businessId, long serviceId) {
        List<Map<String, Object>> rows = jdbc.query(SERVICE_SELECT + "WHERE s.id = ? AND s.business_id = ?",
                (rs, i) -> serviceRow(rs), serviceId, businessId);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Service not found");
        return rows.get(0);
    }

    private static Map<String, Object> serviceRow(java.sql.ResultSet rs) throws java.sql.SQLException {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", rs.getLong("id"));
        m.put("name", rs.getString("name"));
        m.put("description", rs.getString("description"));
        m.put("category", rs.getString("category"));
        m.put("price", rs.getBigDecimal("price"));
        m.put("durationMinutes", rs.getInt("duration"));
        m.put("active", rs.getObject("is_active") == null || rs.getBoolean("is_active"));
        return m;
    }

    private Map<String, Object> staffById(long businessId, long staffId) {
        List<Map<String, Object>> rows = jdbc.query(STAFF_SELECT + "WHERE id = ? AND business_id = ?",
                (rs, i) -> staffRow(rs), staffId, businessId);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Staff member not found");
        Map<String, Object> row = rows.get(0);
        row.put("serviceIds", serviceIdsOf(staffId));
        return row;
    }

    private static Map<String, Object> staffRow(java.sql.ResultSet rs) throws java.sql.SQLException {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", rs.getLong("id"));
        m.put("name", rs.getString("name"));
        m.put("position", rs.getString("position"));
        m.put("bio", rs.getString("bio"));
        m.put("email", rs.getString("email"));
        m.put("phone", rs.getString("phone"));
        m.put("active", rs.getBoolean("active"));
        m.put("visible", rs.getBoolean("visible"));
        return m;
    }

    private List<Long> serviceIdsOf(long staffId) {
        return jdbc.queryForList("SELECT service_id FROM service_staff_assignments WHERE staff_id = ? ORDER BY service_id",
                Long.class, staffId);
    }

    /** Same rule as StaffService#requireUniqueContact: another ACTIVE member of the salon. */
    private void requireUniqueContact(long businessId, String email, String phone, Long excludeId) {
        long exclude = excludeId == null ? -1 : excludeId;
        if (email != null && exists("SELECT 1 FROM staff WHERE business_id = ? AND LOWER(email) = LOWER(?) "
                + "AND COALESCE(is_active, true) = true AND id <> ?", businessId, email, exclude)) {
            throw new CodedStatusException(HttpStatus.CONFLICT,
                    "Bu e-poçtla komanda üzvü artıq mövcuddur", "STAFF_EMAIL_EXISTS");
        }
        if (phone != null && exists("SELECT 1 FROM staff WHERE business_id = ? AND phone = ? "
                + "AND COALESCE(is_active, true) = true AND id <> ?", businessId, phone, exclude)) {
            throw new CodedStatusException(HttpStatus.CONFLICT,
                    "Bu telefonla komanda üzvü artıq mövcuddur", "STAFF_PHONE_EXISTS");
        }
    }

    private Long categoryId(long businessId, String name) {
        List<Long> ids = jdbc.queryForList(
                "SELECT id FROM categories WHERE business_id = ? AND LOWER(name) = LOWER(?) ORDER BY id LIMIT 1",
                Long.class, businessId, name);
        if (!ids.isEmpty()) return ids.get(0);
        return jdbc.queryForObject("INSERT INTO categories (business_id, name) VALUES (?, ?) RETURNING id",
                Long.class, businessId, name);
    }

    private String photoUrl(long businessId, long photoId) {
        List<java.util.UUID> ids = jdbc.queryForList(
                "SELECT upload_id FROM business_photos WHERE id = ? AND business_id = ?",
                java.util.UUID.class, photoId, businessId);
        if (ids.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Photo not found");
        return ImageStorage.urlOf(ids.get(0));
    }

    static Map<String, Object> photoRow(long id, String url, int position, String coverUrl) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", id);
        m.put("url", url);
        m.put("isCover", url != null && url.equals(coverUrl));
        m.put("position", position);
        return m;
    }

    private static Map<String, Object> row(String day, boolean open, String from, String to) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("dayOfWeek", day);
        m.put("isOpen", open);
        m.put("openTime", from);
        m.put("closeTime", to);
        return m;
    }

    private static String summarize(List<Map<String, Object>> rows) {
        StringBuilder sb = new StringBuilder();
        for (Map<String, Object> r : rows) {
            if (sb.length() > 0) sb.append(',');
            sb.append(String.valueOf(r.get("dayOfWeek")).substring(0, 3)).append('=')
                    .append(Boolean.TRUE.equals(r.get("isOpen")) ? r.get("openTime") + "-" + r.get("closeTime") : "closed");
        }
        return sb.toString();
    }

    static LocalTime time(Object v) {
        if (v == null || String.valueOf(v).isBlank()) return null;
        try {
            return LocalTime.parse(String.valueOf(v).trim());
        } catch (DateTimeParseException e) {
            throw bad("Vaxt HH:mm formatında olmalıdır");
        }
    }

    static String validName(Object v, boolean required) {
        String s = strOrNull(v);
        if (s == null || s.length() > 120) throw bad("Ad 1-120 simvol olmalıdır");
        return s;
    }

    static BigDecimal validPrice(Object v, boolean required) {
        if (v == null) throw bad("Qiymət lazımdır");
        BigDecimal p;
        try {
            p = new BigDecimal(String.valueOf(v).trim());
        } catch (NumberFormatException e) {
            throw bad("Qiymət rəqəm olmalıdır");
        }
        if (p.signum() < 0) throw bad("Qiymət mənfi ola bilməz");
        return p;
    }

    static int validDuration(Object v, boolean required) {
        if (v == null) throw bad("Müddət lazımdır");
        int d;
        try {
            d = new BigDecimal(String.valueOf(v).trim()).intValueExact();
        } catch (ArithmeticException | NumberFormatException e) {
            throw bad("Müddət tam ədəd olmalıdır");
        }
        if (d < 5 || d > 720 || d % 5 != 0) throw bad("Müddət 5 ilə 720 dəqiqə arasında və 5-in misli olmalıdır");
        return d;
    }

    private static Boolean parseBool(Object v) {
        if (v instanceof Boolean b) return b;
        if (v == null) return null;
        String s = String.valueOf(v).trim().toLowerCase();
        return s.equals("true") ? Boolean.TRUE : s.equals("false") ? Boolean.FALSE : null;
    }

    private static String str(Object v) {
        return String.valueOf(v).trim();
    }

    private static String strOrNull(Object v) {
        if (v == null) return null;
        String s = String.valueOf(v).trim();
        return s.isEmpty() ? null : s;
    }

    private static void change(StringBuilder sb, String field, Object from, Object to) {
        if (sb.length() > 0) sb.append("; ");
        sb.append(field).append(": ").append(from).append(" -> ").append(to);
    }

    private static Object[] concat(long first, Set<Long> rest) {
        List<Object> all = new ArrayList<>();
        all.add(first);
        all.addAll(new LinkedHashSet<>(rest));
        return all.toArray();
    }

    private static String camel(String column) {
        StringBuilder sb = new StringBuilder();
        boolean up = false;
        for (char c : column.toCharArray()) {
            if (c == '_') up = true;
            else { sb.append(up ? Character.toUpperCase(c) : c); up = false; }
        }
        return sb.toString();
    }

    private static ResponseStatusException bad(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }
}
