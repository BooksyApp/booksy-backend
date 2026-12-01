package com.booksy.business.service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import com.booksy.booking.api.SlotAvailabilityApi;
import com.booksy.business.dto.PublicStudioDto;
import com.booksy.platform.storage.ImageStorage;

/**
 * Read-only discovery extras that sit beside the directory: next free slots, trending salons,
 * the salon gallery, "frequently booked with" and a customer's recommendations. Everything is
 * public data of a listed salon (not suspended, not a test salon); nothing here writes.
 */
@Service
public class SalonDiscoveryService {

    static final int NEXT_SLOTS_DAYS = 14;
    static final String LISTED = "b.status = 'ACTIVE' AND b.suspended_at IS NULL AND b.approval_status = 'APPROVED' AND NOT b.is_test AND b.name NOT LIKE 'QA %'";

    private final JdbcTemplate jdbc;
    private final SlotAvailabilityApi slots;
    private final PublicStudioService studios;

    private final com.github.benmanes.caffeine.cache.Cache<String, List<String>> slotCache =
            com.github.benmanes.caffeine.cache.Caffeine.newBuilder()
                    .expireAfterWrite(java.time.Duration.ofSeconds(30)).maximumSize(5_000).build();

    public SalonDiscoveryService(JdbcTemplate jdbc, SlotAvailabilityApi slots, PublicStudioService studios) {
        this.jdbc = jdbc;
        this.slots = slots;
        this.studios = studios;
    }

    public boolean listed(long businessId) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM businesses b WHERE b.id = ? AND " + LISTED,
                Integer.class, businessId);
        return n != null && n > 0;
    }

    // ------------------------------------------------------------------ next free slots

    /** The next {@code count} free start times of a salon (ISO local date-time), cached under the availability version. */
    public List<String> nextFreeSlots(long businessId, int count) {
        int n = Math.max(1, Math.min(count, 6));
        try {
            String key = businessId + ":" + slots.availabilityVersion(businessId) + ":" + n;
            return slotCache.get(key, k -> {
                List<Long> ids = jdbc.queryForList("SELECT id FROM services WHERE business_id = ? "
                        + "AND COALESCE(is_active, true) AND COALESCE(is_visible, true) ORDER BY id LIMIT 6",
                        Long.class, businessId);
                return slots.nextSlots(businessId, ids, n, NEXT_SLOTS_DAYS).stream().map(LocalDateTime::toString).toList();
            });
        } catch (Exception e) {
            return List.of();
        }
    }

    /** Next slots for several salons at once, keyed by the id the caller sent; unlisted salons are left out. */
    public Map<String, List<String>> nextFreeSlotsFor(Map<String, Long> idsByRaw, int count) {
        Map<String, List<String>> out = new LinkedHashMap<>();
        for (var e : idsByRaw.entrySet()) {
            if (listed(e.getValue())) out.put(e.getKey(), nextFreeSlots(e.getValue(), count));
        }
        return out;
    }

    // ------------------------------------------------------------------ trending

    /** Listed salons ordered by bookings this week (then the last 30 days). */
    public List<PublicStudioDto> trending(Integer limit) {
        int n = limit == null ? 10 : Math.max(1, Math.min(limit, 30));
        return studios.listStudios("", null, null, null, null, null).stream()
                .sorted(Comparator.comparingInt(PublicStudioDto::weeklyBookings).reversed()
                        .thenComparing(Comparator.comparingInt(PublicStudioDto::recentBookings).reversed()))
                .limit(n).toList();
    }

    /**
     * Showcase order for search/home: salons with a cover and photos first (most photos, most reviews, best
     * rating), then the listed salons that do not have them yet (most reviews, best rating), so a new bookable
     * salon is never invisible. Same objects as the studios list.
     */
    public List<PublicStudioDto> showcase(Integer limit) {
        int n = limit == null ? 24 : Math.max(1, Math.min(limit, 60));
        List<PublicStudioDto> all = studios.listStudios("", null, null, null, null, null);
        List<PublicStudioDto> withPhotos = all.stream().filter(SalonDiscoveryService::hasCoverAndPhotos)
                .sorted(Comparator.<PublicStudioDto>comparingInt(d -> d.photos().size()).reversed()
                        .thenComparing(Comparator.<PublicStudioDto>comparingInt(PublicStudioDto::reviewCount).reversed())
                        .thenComparing(Comparator.<PublicStudioDto>comparingDouble(
                                d -> d.ratingAverage() == null ? 0 : d.ratingAverage()).reversed()))
                .toList();
        List<PublicStudioDto> rest = all.stream().filter(d -> !hasCoverAndPhotos(d))
                .sorted(Comparator.<PublicStudioDto>comparingInt(PublicStudioDto::reviewCount).reversed()
                        .thenComparing(Comparator.<PublicStudioDto>comparingDouble(
                                d -> d.ratingAverage() == null ? 0 : d.ratingAverage()).reversed()))
                .toList();
        List<PublicStudioDto> out = new java.util.ArrayList<>(withPhotos);
        out.addAll(rest);
        return out.stream().limit(n).toList();
    }

    private static boolean hasCoverAndPhotos(PublicStudioDto d) {
        return d.coverImageUrl() != null && !d.coverImageUrl().isBlank() && d.photos() != null && !d.photos().isEmpty();
    }

    // ------------------------------------------------------------------ campaigns

    /**
     * Public read for the home blocks: kind = ilk100 (live İlk 100 members), discount (running percent
     * discount, biggest first) or sponsored (promoted/featured). Same listed-salon rule as the directory.
     */
    public List<PublicStudioDto> campaigns(String kind, Integer limit) {
        int n = limit == null ? 12 : Math.max(1, Math.min(limit, 30));
        String k = kind == null ? "" : kind.trim().toLowerCase(java.util.Locale.ROOT);
        java.time.LocalDate today = java.time.LocalDate.now(java.time.ZoneId.of("Asia/Baku"));
        if (!k.equals("ilk100") && !k.equals("discount") && !k.equals("sponsored")) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.BAD_REQUEST, "kind must be ilk100, discount or sponsored");
        }
        var all = studios.listStudios("", null, null, null, null, null).stream();
        return switch (k) {
            case "ilk100" -> all.filter(s -> "live".equals(s.ilk100Status())).limit(n).toList();
            case "discount" -> all.filter(s -> s.discountPercent() != null && s.discountPercent() > 0
                            && (s.discountEndsOn() == null || !s.discountEndsOn().isBefore(today)))
                    .sorted(Comparator.comparingDouble(PublicStudioDto::discountPercent).reversed()).limit(n).toList();
            case "sponsored" -> all.filter(s -> s.featured() || s.promoToken() != null).limit(n).toList();
            default -> throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.BAD_REQUEST, "kind must be ilk100, discount or sponsored");
        };
    }

    // ------------------------------------------------------------------ recommendations

    /**
     * Salons for this customer: categories they have booked before first, salons they have not
     * visited ahead of ones they have, busiest this week first. Falls back to trending.
     */
    public List<PublicStudioDto> recommendations(String email, Integer limit) {
        int n = limit == null ? 10 : Math.max(1, Math.min(limit, 30));
        Map<String, Integer> catWeight = new HashMap<>();
        java.util.Set<Long> visited = new java.util.HashSet<>();
        try {
            jdbc.query("SELECT a.business_id, b.category, COUNT(*) FROM appointments a JOIN businesses b ON b.id = a.business_id "
                    + "WHERE LOWER(a.client_email) = LOWER(?) AND a.status <> 'CANCELLED' GROUP BY a.business_id, b.category",
                    (org.springframework.jdbc.core.RowCallbackHandler) rs -> {
                        visited.add(rs.getLong(1));
                        if (rs.getString(2) != null) catWeight.merge(norm(rs.getString(2)), rs.getInt(3), Integer::sum);
                    }, email);
        } catch (org.springframework.dao.DataAccessException e) {
            // no history: plain trending
        }
        return studios.listStudios("", null, null, null, null, null).stream()
                .sorted(Comparator.<PublicStudioDto>comparingInt(s -> -score(s, catWeight, visited)))
                .limit(n).toList();
    }

    static int score(PublicStudioDto s, Map<String, Integer> catWeight, java.util.Set<Long> visited) {
        int sc = Math.min(s.weeklyBookings(), 50) + (s.verified() ? 2 : 0);
        if (s.category() != null && catWeight.containsKey(norm(s.category()))) sc += 100 + Math.min(catWeight.get(norm(s.category())), 20);
        if (visited.contains(s.id())) sc -= 60;
        return sc;
    }

    static String norm(String c) {
        return c == null ? "" : c.toLowerCase(java.util.Locale.ROOT).replaceAll("[^a-z0-9]", "");
    }

    // ------------------------------------------------------------------ featured reviews

    /**
     * Good recent reviews (4-5 stars, a real sentence, not hidden) of listed salons, one per salon,
     * for the home page. Names are first names only.
     */
    public List<Map<String, Object>> featuredReviews(Integer limit) {
        return featuredReviews(limit, com.booksy.moderation.api.CustomerBlocksApi.Blocks.NONE);
    }

    /** Same, without blocked salons and the reviews of authors this customer hid (Guideline 1.2). */
    public List<Map<String, Object>> featuredReviews(Integer limit, com.booksy.moderation.api.CustomerBlocksApi.Blocks blocks) {
        int n = Math.max(1, Math.min(limit == null ? 6 : limit, 20));
        return jdbc.query("SELECT DISTINCT ON (b.id) r.public_id AS rid, r.rating, r.comment, r.created_at, u.first_name,"
                + " b.id AS b_id, r.user_id AS r_uid,"
                + " b.public_id AS bpid, b.name, b.public_code, b.city, b.cover_image_url, st.name AS staff_name,"
                + " (SELECT rp.upload_id FROM review_photos rp WHERE rp.review_id = r.id ORDER BY rp.position LIMIT 1) AS photo"
                + " FROM reviews r JOIN businesses b ON b.id = r.business_id LEFT JOIN users u ON u.id = r.user_id"
                + " LEFT JOIN staff st ON st.id = r.staff_id"
                + " WHERE " + LISTED + " AND b.cover_image_url IS NOT NULL AND EXISTS (SELECT 1 FROM business_photos bp WHERE bp.business_id = b.id)"
                + " AND r.hidden = false AND r.rating >= 4 AND LENGTH(TRIM(r.comment)) >= 20"
                + " ORDER BY b.id, r.created_at DESC",
                (rs, i) -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", rs.getObject("rid", UUID.class) == null ? null : rs.getObject("rid", UUID.class).toString());
                    m.put("rating", rs.getInt("rating"));
                    m.put("comment", rs.getString("comment").trim());
                    m.put("authorName", rs.getString("first_name"));
                    m.put("createdAt", rs.getTimestamp("created_at").toLocalDateTime().toString());
                    m.put("salonId", rs.getObject("bpid", UUID.class).toString());
                    m.put("salonName", rs.getString("name"));
                    String code = rs.getString("public_code");
                    m.put("salonSlug", code == null ? null : com.booksy.business.api.SalonSlugs.slug(rs.getString("name"), code));
                    m.put("salonCity", rs.getString("city"));
                    m.put("salonCoverUrl", rs.getString("cover_image_url"));
                    m.put("staffName", rs.getString("staff_name"));
                    UUID ph = rs.getObject("photo", UUID.class);
                    m.put("photoUrl", ph == null ? null : ImageStorage.urlOf(ph));
                    long uid = rs.getLong("r_uid");
                    Long author = rs.wasNull() ? null : uid;
                    boolean hidden = blocks.salon(rs.getLong("b_id")) || blocks.user(author);
                    return hidden ? null : m;
                }).stream().filter(java.util.Objects::nonNull)
                .sorted((a, b) -> String.valueOf(b.get("createdAt")).compareTo(String.valueOf(a.get("createdAt"))))
                .limit(n).toList();
    }

    // ------------------------------------------------------------------ gallery

    /** The salon's gallery photos and approved looks; {@code category} keeps only looks of that service category. */
    public List<Map<String, Object>> gallery(long businessId, String category) {
        if (!listed(businessId)) throw new org.springframework.web.server.ResponseStatusException(
                org.springframework.http.HttpStatus.NOT_FOUND);
        List<Map<String, Object>> out = new ArrayList<>();
        boolean all = category == null || category.isBlank();
        if (all) {
            for (UUID u : jdbc.queryForList("SELECT upload_id FROM business_photos WHERE business_id = ? ORDER BY position, id",
                    UUID.class, businessId)) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("id", u.toString());
                m.put("url", ImageStorage.urlOf(u));
                m.put("kind", "photo");
                m.put("title", null);
                m.put("serviceName", null);
                m.put("category", null);
                out.add(m);
            }
        }
        String want = norm(category);
        jdbc.query("SELECT l.public_id, l.upload_id, l.title, s.name AS sname, c.name AS cname FROM looks l "
                + "LEFT JOIN services s ON s.id = l.service_id LEFT JOIN categories c ON c.id = s.category_id "
                + "WHERE l.business_id = ? AND l.status = 'APPROVED' ORDER BY l.created_at DESC, l.id DESC LIMIT 200",
                (org.springframework.jdbc.core.RowCallbackHandler) rs -> {
                    String cname = rs.getString("cname");
                    if (!all && !norm(cname).equals(want)) return;
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", rs.getObject("public_id", UUID.class).toString());
                    m.put("url", ImageStorage.urlOf(rs.getObject("upload_id", UUID.class)));
                    m.put("kind", "look");
                    m.put("title", rs.getString("title"));
                    m.put("serviceName", rs.getString("sname"));
                    m.put("category", cname);
                    out.add(m);
                }, businessId);
        return out;
    }

    // ------------------------------------------------------------------ frequently booked with

    /** Other services of the same salon most often booked in the same visit as {@code serviceId}. */
    public List<Map<String, Object>> frequentlyBookedWith(long businessId, long serviceId, Integer limit) {
        if (!listed(businessId)) throw new org.springframework.web.server.ResponseStatusException(
                org.springframework.http.HttpStatus.NOT_FOUND);
        int n = limit == null ? 3 : Math.max(1, Math.min(limit, 10));
        return jdbc.query("SELECT s.public_id, s.name, s.price, s.duration, NULLIF(s.image_url, '') AS image_url, x.n FROM ("
                + " SELECT a2.service_id, COUNT(DISTINCT a2.visit_id) AS n FROM appointments a1"
                + " JOIN appointments a2 ON a2.visit_id = a1.visit_id AND a2.service_id <> a1.service_id"
                + " WHERE a1.business_id = ? AND a2.business_id = ? AND a1.service_id = ? AND a1.visit_id IS NOT NULL"
                + " AND a1.status <> 'CANCELLED' AND a2.status <> 'CANCELLED' GROUP BY a2.service_id) x"
                + " JOIN services s ON s.id = x.service_id AND s.business_id = ?"
                + " WHERE COALESCE(s.is_active, true) AND COALESCE(s.is_visible, true) ORDER BY x.n DESC, s.id LIMIT " + n,
                (rs, i) -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("serviceId", rs.getObject("public_id", UUID.class).toString());
                    m.put("name", rs.getString("name"));
                    m.put("price", rs.getBigDecimal("price") == null ? null : rs.getBigDecimal("price").doubleValue());
                    int d = rs.getInt("duration");
                    m.put("durationMinutes", rs.wasNull() ? null : d);
                    m.put("photoUrl", rs.getString("image_url"));
                    m.put("count", rs.getInt("n"));
                    return m;
                }, businessId, businessId, serviceId, businessId);
    }
}
