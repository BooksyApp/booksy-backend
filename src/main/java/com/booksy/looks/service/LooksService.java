package com.booksy.looks.service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.business.api.SalonSlugs;
import com.booksy.platform.storage.ImageStorage;

/**
 * Looks: a salon's photos of finished work, tagged with the service and the specialist.
 * Only APPROVED looks of a listed salon ever leave through a public method; the salon sees
 * its own looks in every state, and every salon-side call is matched on business_id.
 * All ids in the output are public UUIDs (strings), never internal numbers.
 */
@Service
public class LooksService {

    public static final String PENDING = "PENDING";
    public static final String APPROVED = "APPROVED";
    public static final String REJECTED = "REJECTED";
    public static final String HIDDEN = "HIDDEN";

    static final int MAX_LOOKS_PER_SALON = 200;
    static final int CANDIDATES = 300;

    /** Same visibility rule as the public directory (PublicStudioService.LISTED_SALON). */
    static final String LISTED = "b.status = 'ACTIVE' AND b.suspended_at IS NULL AND b.approval_status = 'APPROVED' AND NOT b.is_test AND b.name NOT LIKE 'QA %'"
            + " AND (b.country_code IS NULL OR EXISTS (SELECT 1 FROM supported_countries c"
            + "   WHERE c.code = b.country_code AND c.active = true))";

    private static final String SELECT = "SELECT l.id AS l_id, l.public_id AS l_pid, l.title, l.upload_id, l.price_from,"
            + " l.tags, l.photo_tags, l.created_at, l.status, l.reject_note,"
            + " b.id AS b_id, b.public_id AS b_pid, b.name AS b_name, b.public_code, b.city, b.currency, b.category,"
            + " b.latitude, b.longitude, b.logo_url,"
            + " s.public_id AS s_pid, s.name AS s_name, s.duration AS s_duration, s.price AS s_price,"
            + " st.public_id AS st_pid, st.name AS st_name, st.avatar_url AS st_avatar,"
            + " (SELECT COUNT(*) FROM appointments a WHERE a.business_id = l.business_id"
            + "    AND (l.service_id IS NULL OR a.service_id = l.service_id)"
            + "    AND (l.staff_id IS NULL OR a.staff_id = l.staff_id)"
            + "    AND a.appointment_date >= CURRENT_DATE - 7 AND a.status <> 'CANCELLED') AS weekly,"
            + " (SELECT COUNT(*) FROM saved_looks sl WHERE sl.look_id = l.id) AS saves,"
            + " (SELECT COUNT(*) FROM look_likes ll WHERE ll.look_id = l.id) AS likes"
            + " FROM looks l JOIN businesses b ON b.id = l.business_id"
            + " LEFT JOIN services s ON s.id = l.service_id LEFT JOIN staff st ON st.id = l.staff_id";

    private final JdbcTemplate jdbc;
    private final ImageStorage images;

    public LooksService(JdbcTemplate jdbc, ImageStorage images) {
        this.jdbc = jdbc;
        this.images = images;
    }

    private record Row(long lookId, long businessId, Double lat, Double lng, int weekly, java.time.LocalDateTime createdAt,
                       Map<String, Object> json) {}

    private Row map(java.sql.ResultSet rs, boolean withStatus) throws java.sql.SQLException {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", rs.getObject("l_pid", UUID.class).toString());
        m.put("salonId", rs.getObject("b_pid", UUID.class).toString());
        m.put("salonName", rs.getString("b_name"));
        String code = rs.getString("public_code");
        m.put("salonSlug", code == null ? null : SalonSlugs.slug(rs.getString("b_name"), code));
        m.put("salonCity", rs.getString("city"));
        m.put("salonLogoUrl", rs.getString("logo_url"));
        m.put("photoUrl", ImageStorage.urlOf(rs.getObject("upload_id", UUID.class)));
        m.put("title", rs.getString("title"));
        UUID sp = rs.getObject("s_pid", UUID.class);
        m.put("serviceId", sp == null ? null : sp.toString());
        m.put("serviceName", rs.getString("s_name"));
        UUID tp = rs.getObject("st_pid", UUID.class);
        m.put("staffId", tp == null ? null : tp.toString());
        m.put("staffName", rs.getString("st_name"));
        m.put("staffAvatarUrl", rs.getString("st_avatar"));
        BigDecimal price = rs.getBigDecimal("price_from");
        if (price == null) price = rs.getBigDecimal("s_price");
        m.put("priceFrom", price == null ? null : price.doubleValue());
        m.put("currency", rs.getString("currency"));
        int dur = rs.getInt("s_duration");
        m.put("durationMinutes", rs.wasNull() ? null : dur);
        String tags = rs.getString("tags");
        List<String> tagList = new ArrayList<>();
        if (tags != null) {
            for (String t : tags.split(",")) if (!t.isBlank()) tagList.add(t.trim());
        }
        m.put("tags", tagList);
        m.put("photoTags", rs.getString("photo_tags"));
        m.put("category", rs.getString("category"));
        int weekly = rs.getInt("weekly");
        m.put("weeklyBookings", weekly);
        m.put("saveCount", rs.getInt("saves"));
        m.put("likeCount", rs.getInt("likes"));
        java.sql.Timestamp ts = rs.getTimestamp("created_at");
        m.put("createdAt", ts == null ? null : ts.toLocalDateTime().toString());
        if (withStatus) {
            m.put("status", rs.getString("status"));
            m.put("rejectNote", rs.getString("reject_note"));
        }
        double la = rs.getDouble("latitude");
        Double lat = rs.wasNull() ? null : la;
        double lo = rs.getDouble("longitude");
        Double lng = rs.wasNull() ? null : lo;
        return new Row(rs.getLong("l_id"), rs.getLong("b_id"), lat, lng, weekly,
                ts == null ? null : ts.toLocalDateTime(), m);
    }

    // ---------------------------------------------------------------- public

    /** The feed. mode: forYou (default, salons interleaved), nearby (needs lat/lng), trend (this week's bookings). */
    public Map<String, Object> feed(String mode, String category, Double lat, Double lng, Integer limit, String cursor) {
        return feed(mode, category, lat, lng, limit, cursor, java.util.Set.of());
    }

    /** Same, without the salons this customer blocked (Guideline 1.2). */
    public Map<String, Object> feed(String mode, String category, Double lat, Double lng, Integer limit, String cursor,
            java.util.Set<Long> hiddenSalons) {
        String md = mode == null ? "forYou" : mode.trim().toLowerCase(Locale.ROOT);
        if (md.equals("trending")) md = "trend";
        if (md.equals("foryou")) md = "forYou";
        StringBuilder sql = new StringBuilder(SELECT + " WHERE l.status = 'APPROVED' AND " + LISTED);
        List<Object> args = new ArrayList<>();
        if (category != null && !category.isBlank()) {
            sql.append(" AND regexp_replace(LOWER(COALESCE(b.category, '')), '[^a-z0-9]', '', 'g')"
                    + " = regexp_replace(LOWER(?), '[^a-z0-9]', '', 'g')");
            args.add(category.trim());
        }
        sql.append(" ORDER BY l.created_at DESC, l.id DESC LIMIT ").append(CANDIDATES);
        List<Row> rows = new ArrayList<>(jdbc.query(sql.toString(), (rs, i) -> map(rs, false), args.toArray()));
        rows.removeIf(r -> hiddenSalons.contains(r.businessId()));
        switch (md) {
            case "trend" -> rows.sort(Comparator.comparingInt(Row::weekly).reversed()
                    .thenComparing(Row::createdAt, Comparator.nullsLast(Comparator.reverseOrder())));
            case "nearby" -> {
                if (lat != null && lng != null) {
                    for (Row r : rows) {
                        r.json().put("distanceKm", r.lat() == null || r.lng() == null ? null
                                : Math.round(km(lat, lng, r.lat(), r.lng()) * 10d) / 10d);
                    }
                    rows.sort(Comparator.comparingDouble(r -> r.lat() == null || r.lng() == null
                            ? Double.MAX_VALUE : km(lat, lng, r.lat(), r.lng())));
                }
            }
            default -> rows = interleave(rows);
        }
        return page(rows, limit, cursor);
    }

    /** The look with the most bookings in the last 7 days, or null when no look was booked (the home shows nothing then). */
    public Map<String, Object> weeklyTop() {
        return weeklyTop(java.util.Set.of());
    }

    public Map<String, Object> weeklyTop(java.util.Set<Long> hiddenSalons) {
        List<Row> rows = new ArrayList<>(jdbc.query(SELECT + " WHERE l.status = 'APPROVED' AND " + LISTED
                + " ORDER BY l.created_at DESC LIMIT " + CANDIDATES, (rs, i) -> map(rs, false)));
        return rows.stream().filter(r -> r.weekly() > 0 && !hiddenSalons.contains(r.businessId()))
                .max(Comparator.comparingInt(Row::weekly)
                        .thenComparing(Row::createdAt, Comparator.nullsFirst(Comparator.naturalOrder())))
                .map(Row::json).orElse(null);
    }

    public Map<String, Object> one(UUID publicId) {
        List<Row> rows = jdbc.query(SELECT + " WHERE l.public_id = ? AND l.status = 'APPROVED' AND " + LISTED,
                (rs, i) -> map(rs, false), publicId);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        return rows.get(0).json();
    }

    public Map<String, Object> ofStudio(long businessId, Integer limit, String cursor) {
        List<Row> rows = jdbc.query(SELECT + " WHERE l.business_id = ? AND l.status = 'APPROVED' AND " + LISTED
                + " ORDER BY l.created_at DESC, l.id DESC LIMIT " + CANDIDATES, (rs, i) -> map(rs, false), businessId);
        if (rows.isEmpty() && !listed(businessId)) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        return page(rows, limit, cursor);
    }

    /** Highlights of a salon for the stories rail: its approved looks grouped by service, newest cover first. */
    public List<Map<String, Object>> highlights(long businessId) {
        if (!listed(businessId)) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        return jdbc.query("SELECT s.public_id AS sid, s.name, COUNT(*) AS n,"
                + " (SELECT l2.upload_id FROM looks l2 WHERE l2.business_id = l.business_id AND l2.service_id = s.id"
                + "   AND l2.status = 'APPROVED' ORDER BY l2.created_at DESC, l2.id DESC LIMIT 1) AS cover,"
                + " MAX(l.created_at) AS latest"
                + " FROM looks l JOIN services s ON s.id = l.service_id"
                + " WHERE l.business_id = ? AND l.status = 'APPROVED'"
                + " GROUP BY s.id, s.public_id, s.name, l.business_id ORDER BY latest DESC LIMIT 20",
                (rs, i) -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", rs.getObject("sid", UUID.class).toString());
                    m.put("title", rs.getString("name"));
                    m.put("coverUrl", ImageStorage.urlOf(rs.getObject("cover", UUID.class)));
                    m.put("count", rs.getInt("n"));
                    return m;
                }, businessId);
    }

    /** Stories rail: listed salons that have approved looks, the one with the newest look first. */
    public List<Map<String, Object>> stories(Integer limit) {
        return stories(limit, java.util.Set.of());
    }

    /** Same, without the salons this customer blocked. */
    public List<Map<String, Object>> stories(Integer limit, java.util.Set<Long> hiddenSalons) {
        int n = limit == null ? 20 : Math.max(1, Math.min(limit, 50));
        List<Long> skip = new ArrayList<>(hiddenSalons);
        String not = skip.isEmpty() ? "" : " AND b.id NOT IN (" + String.join(",", java.util.Collections.nCopies(skip.size(), "?")) + ")";
        return jdbc.query("SELECT b.public_id AS bid, b.name, b.public_code,"
                + " (SELECT l2.upload_id FROM looks l2 WHERE l2.business_id = b.id AND l2.status = 'APPROVED'"
                + "   ORDER BY l2.created_at DESC, l2.id DESC LIMIT 1) AS cover,"
                + " COUNT(l.id) AS n, MAX(l.created_at) AS latest"
                + " FROM businesses b JOIN looks l ON l.business_id = b.id AND l.status = 'APPROVED'"
                + " WHERE " + LISTED + not + " GROUP BY b.id, b.public_id, b.name, b.public_code"
                + " ORDER BY latest DESC LIMIT " + n,
                (rs, i) -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("salonId", rs.getObject("bid", UUID.class).toString());
                    m.put("name", rs.getString("name"));
                    String code = rs.getString("public_code");
                    m.put("salonSlug", code == null ? null : SalonSlugs.slug(rs.getString("name"), code));
                    m.put("coverUrl", ImageStorage.urlOf(rs.getObject("cover", UUID.class)));
                    m.put("lookCount", rs.getInt("n"));
                    m.put("seenByMe", false);
                    java.sql.Timestamp latest = rs.getTimestamp("latest");
                    m.put("latestAt", latest == null ? null : latest.toLocalDateTime().toString());
                    return m;
                }, skip.toArray());
    }

    private boolean listed(long businessId) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM businesses b WHERE b.id = ? AND " + LISTED,
                Integer.class, businessId);
        return n != null && n > 0;
    }

    // -------------------------------------------------------- customer saves

    @Transactional
    public void save(long userId, UUID lookPublicId) {
        Long id = jdbc.query("SELECT l.id FROM looks l JOIN businesses b ON b.id = l.business_id"
                + " WHERE l.public_id = ? AND l.status = 'APPROVED' AND " + LISTED,
                rs -> rs.next() ? rs.getLong(1) : null, lookPublicId);
        if (id == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        jdbc.update("INSERT INTO saved_looks (user_id, look_id) VALUES (?, ?) ON CONFLICT DO NOTHING", userId, id);
    }

    @Transactional
    public void unsave(long userId, UUID lookPublicId) {
        jdbc.update("DELETE FROM saved_looks WHERE user_id = ? AND look_id = (SELECT id FROM looks WHERE public_id = ?)",
                userId, lookPublicId);
    }

    @Transactional
    public void like(long userId, UUID lookPublicId) {
        Long id = jdbc.query("SELECT l.id FROM looks l JOIN businesses b ON b.id = l.business_id"
                + " WHERE l.public_id = ? AND l.status = 'APPROVED' AND " + LISTED,
                rs -> rs.next() ? rs.getLong(1) : null, lookPublicId);
        if (id == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        jdbc.update("INSERT INTO look_likes (user_id, look_id) VALUES (?, ?) ON CONFLICT DO NOTHING", userId, id);
    }

    @Transactional
    public void unlike(long userId, UUID lookPublicId) {
        jdbc.update("DELETE FROM look_likes WHERE user_id = ? AND look_id = (SELECT id FROM looks WHERE public_id = ?)",
                userId, lookPublicId);
    }

    /** The stories rail for a signed-in customer: {@code seenByMe} is true once they opened the salon's newest look. */
    public List<Map<String, Object>> storiesFor(long userId, Integer limit) {
        return storiesFor(userId, limit, java.util.Set.of());
    }

    public List<Map<String, Object>> storiesFor(long userId, Integer limit, java.util.Set<Long> hiddenSalons) {
        List<Map<String, Object>> rows = stories(limit, hiddenSalons);
        Map<UUID, java.sql.Timestamp> seen = new java.util.HashMap<>();
        jdbc.query("SELECT b.public_id, ss.seen_at FROM story_seen ss JOIN businesses b ON b.id = ss.business_id"
                + " WHERE ss.user_id = ?", (org.springframework.jdbc.core.RowCallbackHandler) rs ->
                        seen.put(rs.getObject(1, UUID.class), rs.getTimestamp(2)), userId);
        for (Map<String, Object> r : rows) {
            java.sql.Timestamp at = seen.get(UUID.fromString((String) r.get("salonId")));
            String latest = (String) r.get("latestAt");
            r.put("seenByMe", at != null && latest != null && !at.toLocalDateTime().isBefore(java.time.LocalDateTime.parse(latest)));
        }
        return rows;
    }

    /** Marks a salon's stories as seen now (no-op for an unlisted salon). */
    @Transactional
    public void markStoriesSeen(long userId, UUID salonPublicId) {
        Long id = jdbc.query("SELECT b.id FROM businesses b WHERE b.public_id = ? AND " + LISTED,
                rs -> rs.next() ? rs.getLong(1) : null, salonPublicId);
        if (id == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        jdbc.update("INSERT INTO story_seen (user_id, business_id, seen_at) VALUES (?, ?, NOW())"
                + " ON CONFLICT (user_id, business_id) DO UPDATE SET seen_at = NOW()", userId, id);
    }

    /** The caller's saved looks, newest save first. A look that is no longer public drops out. */
    public Map<String, Object> saved(long userId, Integer limit, String cursor) {
        List<Row> rows = jdbc.query(SELECT + " JOIN saved_looks mine ON mine.look_id = l.id AND mine.user_id = ?"
                + " WHERE l.status = 'APPROVED' AND " + LISTED + " ORDER BY mine.created_at DESC LIMIT " + CANDIDATES,
                (rs, i) -> map(rs, false), userId);
        for (Row r : rows) r.json().put("savedByMe", true);
        return page(rows, limit, cursor);
    }

    // ------------------------------------------------------------ salon side

    public List<Map<String, Object>> listOwn(long businessId) {
        return jdbc.query(SELECT + " WHERE l.business_id = ? ORDER BY l.created_at DESC, l.id DESC",
                (rs, i) -> map(rs, true).json(), businessId);
    }

    @Transactional
    public Map<String, Object> create(long businessId, long userId, String upload, String title, Long staffId,
                                      Long serviceId, BigDecimal priceFrom, List<String> tags, String photoTags) {
        requireTag(businessId, staffId, serviceId);
        UUID up = images.requireOwned(userId, ImageStorage.Purpose.LOOK, List.of(upload == null ? "" : upload)).get(0);
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM looks WHERE business_id = ?", Integer.class, businessId);
        if (count != null && count >= MAX_LOOKS_PER_SALON) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "A salon can hold up to " + MAX_LOOKS_PER_SALON + " looks. Remove one first.");
        }
        Integer taken = jdbc.queryForObject("SELECT COUNT(*) FROM looks WHERE upload_id = ?", Integer.class, up);
        if (taken != null && taken > 0) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "That photo is already a look.");
        }
        boolean auto = autoPublish(businessId);
        Long id = jdbc.queryForObject("INSERT INTO looks (business_id, upload_id, title, service_id, staff_id, price_from, tags, photo_tags, status,"
                + " reviewed_at, reviewed_by) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, " + (auto ? "NOW(), 'auto'" : "NULL, NULL")
                + ") RETURNING id", Long.class,
                businessId, up, text(title, 120), serviceId, staffId, nonNegative(priceFrom), tagsOf(tags), cleanPhotoTags(photoTags),
                auto ? APPROVED : PENDING);
        return ownOne(businessId, id);
    }

    /** Editing sends the look back to review: the photo may be unchanged, the words and tags are not. */
    @Transactional
    public Map<String, Object> update(long businessId, UUID lookPublicId, String title, Long staffId, Long serviceId,
                                      BigDecimal priceFrom, List<String> tags) {
        requireTag(businessId, staffId, serviceId);
        Long id = ownId(businessId, lookPublicId);
        boolean auto = autoPublish(businessId);
        // post-moderation: an edit stays public, but a look an admin hid or rejected never comes back by itself
        jdbc.update("UPDATE looks SET title = ?, staff_id = ?, service_id = ?, price_from = ?, tags = ?,"
                + " status = CASE WHEN ? AND status NOT IN ('HIDDEN', 'REJECTED') THEN 'APPROVED' ELSE 'PENDING' END,"
                + " reviewed_at = CASE WHEN ? AND status NOT IN ('HIDDEN', 'REJECTED') THEN reviewed_at ELSE NULL END,"
                + " reviewed_by = CASE WHEN ? AND status NOT IN ('HIDDEN', 'REJECTED') THEN reviewed_by ELSE NULL END,"
                + " reject_note = NULL WHERE id = ? AND business_id = ?",
                text(title, 120), staffId, serviceId, nonNegative(priceFrom), tagsOf(tags), auto, auto, auto, id, businessId);
        return ownOne(businessId, id);
    }

    @Transactional
    public void delete(long businessId, UUID lookPublicId) {
        Long id = ownId(businessId, lookPublicId);
        List<UUID> up = jdbc.queryForList("SELECT upload_id FROM looks WHERE id = ? AND business_id = ?",
                UUID.class, id, businessId);
        jdbc.update("DELETE FROM looks WHERE id = ? AND business_id = ?", id, businessId);
        if (!up.isEmpty()) images.delete(up.get(0));
    }

    private Map<String, Object> ownOne(long businessId, long id) {
        return jdbc.query(SELECT + " WHERE l.id = ? AND l.business_id = ?", (rs, i) -> map(rs, true).json(), id, businessId)
                .get(0);
    }

    private Long ownId(long businessId, UUID lookPublicId) {
        Long id = jdbc.query("SELECT id FROM looks WHERE public_id = ? AND business_id = ?",
                rs -> rs.next() ? rs.getLong(1) : null, lookPublicId, businessId);
        if (id == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        return id;
    }

    /** The tagged staff member and service must belong to this salon. */
    private void requireTag(long businessId, Long staffId, Long serviceId) {
        if (staffId != null) {
            Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM staff WHERE id = ? AND business_id = ?",
                    Integer.class, staffId, businessId);
            if (n == null || n == 0) throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "That specialist is not in this salon.");
        }
        if (serviceId != null) {
            Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM services WHERE id = ? AND business_id = ?",
                    Integer.class, serviceId, businessId);
            if (n == null || n == 0) throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "That service is not in this salon.");
        }
    }

    // ----------------------------------------------------------------- admin

    public List<Map<String, Object>> adminList(String status) {
        String st = status == null || status.isBlank() ? PENDING : status.trim().toUpperCase(Locale.ROOT);
        if (!List.of(PENDING, APPROVED, REJECTED, HIDDEN, "REPORTED").contains(st)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "status must be PENDING, APPROVED, REJECTED, HIDDEN or REPORTED");
        }
        boolean reported = "REPORTED".equals(st);
        List<Map<String, Object>> rows = jdbc.query(SELECT + (reported
                ? " WHERE l.status = 'APPROVED' AND EXISTS (SELECT 1 FROM look_reports r WHERE r.look_id = l.id AND r.resolved_at IS NULL)"
                : " WHERE l.status = ?") + " ORDER BY l.created_at DESC, l.id DESC LIMIT 200",
                (rs, i) -> map(rs, true).json(), reported ? new Object[0] : new Object[] {st});
        Map<String, Integer> counts = new java.util.HashMap<>();
        jdbc.query("SELECT l.public_id, COUNT(*) FROM look_reports r JOIN looks l ON l.id = r.look_id"
                + " WHERE r.resolved_at IS NULL GROUP BY l.public_id",
                (org.springframework.jdbc.core.RowCallbackHandler) rs -> counts.put(rs.getString(1), rs.getInt(2)));
        for (Map<String, Object> m : rows) m.put("reportCount", counts.getOrDefault(String.valueOf(m.get("id")), 0));
        return rows;
    }

    /** Admin takes a look off the public feed (post-moderation). Open reports on it are closed. */
    @Transactional
    public Map<String, Object> hide(UUID lookPublicId, String note, String adminEmail) {
        int n = jdbc.update("UPDATE looks SET status = 'HIDDEN', reviewed_at = NOW(), reviewed_by = ?, reject_note = ?"
                + " WHERE public_id = ?", adminEmail, text(note, 200), lookPublicId);
        if (n == 0) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        resolveReports(lookPublicId);
        return jdbc.query(SELECT + " WHERE l.public_id = ?", (rs, i) -> map(rs, true).json(), lookPublicId).get(0);
    }

    /** Admin looked at the reports and the look stays. */
    @Transactional
    public void resolveReports(UUID lookPublicId) {
        jdbc.update("UPDATE look_reports SET resolved_at = NOW() WHERE resolved_at IS NULL"
                + " AND look_id = (SELECT id FROM looks WHERE public_id = ?)", lookPublicId);
    }

    /** A customer flags an approved look. One report per customer per look. */
    @Transactional
    public void report(long userId, UUID lookPublicId, String reason) {
        Long id = jdbc.query("SELECT id FROM looks WHERE public_id = ? AND status = 'APPROVED'",
                rs -> rs.next() ? rs.getLong(1) : null, lookPublicId);
        if (id == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        jdbc.update("INSERT INTO look_reports (look_id, user_id, reason) VALUES (?, ?, ?)"
                + " ON CONFLICT (look_id, user_id) DO UPDATE SET reason = EXCLUDED.reason, resolved_at = NULL",
                id, userId, text(reason, 200));
    }

    public boolean autoPublish(long businessId) {
        Boolean b = jdbc.queryForObject("SELECT looks_auto_publish FROM businesses WHERE id = ?", Boolean.class, businessId);
        return Boolean.TRUE.equals(b);
    }

    public void setAutoPublish(long businessId, boolean on) {
        jdbc.update("UPDATE businesses SET looks_auto_publish = ? WHERE id = ?", on, businessId);
    }

    @Transactional
    public Map<String, Object> review(UUID lookPublicId, boolean approve, String note, String adminEmail) {
        int n = jdbc.update("UPDATE looks SET status = ?, reviewed_at = NOW(), reviewed_by = ?, reject_note = ?"
                + " WHERE public_id = ?", approve ? APPROVED : REJECTED, adminEmail,
                approve ? null : text(note, 200), lookPublicId);
        if (n == 0) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        return jdbc.query(SELECT + " WHERE l.public_id = ?", (rs, i) -> map(rs, true).json(), lookPublicId).get(0);
    }

    // --------------------------------------------------------------- helpers

    private static Map<String, Object> page(List<Row> rows, Integer limit, String cursor) {
        int size = limit == null ? 20 : Math.max(1, Math.min(limit, 50));
        int from = 0;
        try {
            if (cursor != null && !cursor.isBlank()) from = Math.max(0, Integer.parseInt(cursor.trim()));
        } catch (NumberFormatException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "cursor must be a number from a previous page");
        }
        int to = Math.min(rows.size(), from + size);
        List<Map<String, Object>> items = from >= rows.size() ? List.of()
                : rows.subList(from, to).stream().map(Row::json).toList();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("items", items);
        out.put("nextCursor", to < rows.size() ? String.valueOf(to) : null);
        return out;
    }

    /** Round-robin across salons so one prolific salon does not fill the feed. */
    static List<Row> interleave(List<Row> rows) {
        Map<Long, List<Row>> by = new LinkedHashMap<>();
        for (Row r : rows) by.computeIfAbsent(r.businessId(), k -> new ArrayList<>()).add(r);
        List<Row> out = new ArrayList<>(rows.size());
        for (int i = 0; out.size() < rows.size(); i++) {
            for (List<Row> l : by.values()) if (i < l.size()) out.add(l.get(i));
        }
        return out;
    }

    static double km(double lat1, double lng1, double lat2, double lng2) {
        double dLat = Math.toRadians(lat2 - lat1);
        double dLng = Math.toRadians(lng2 - lng1);
        double a = Math.sin(dLat / 2) * Math.sin(dLat / 2) + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2))
                * Math.sin(dLng / 2) * Math.sin(dLng / 2);
        return 6371d * 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
    }

    static String text(String s, int max) {
        if (s == null || s.isBlank()) return null;
        String t = s.trim();
        return t.length() > max ? t.substring(0, max) : t;
    }

    /** Opaque client JSON of tag stickers: kept as is when it looks like a JSON array and is short, else dropped. */
    static String cleanPhotoTags(String t) {
        return t == null || t.length() > 2000 || !t.startsWith("[") ? null : t;
    }

    static String tagsOf(List<String> tags) {
        if (tags == null || tags.isEmpty()) return null;
        String joined = tags.stream().filter(t -> t != null && !t.isBlank())
                .map(t -> t.trim().replace(",", " ")).limit(8).collect(java.util.stream.Collectors.joining(","));
        return joined.isEmpty() ? null : text(joined, 200);
    }

    private static BigDecimal nonNegative(BigDecimal p) {
        if (p == null) return null;
        if (p.signum() < 0) throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "Price cannot be negative.");
        return p;
    }
}
