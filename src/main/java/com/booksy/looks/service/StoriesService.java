package com.booksy.looks.service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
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
 * Stories v2: a salon posts a photo or a short video that disappears after 24 hours. Public reads show active
 * stories of listed salons only; customers' views are counted once per story. Old looks-based stories stay as is.
 */
@Service
public class StoriesService {

    static final int MAX_ACTIVE_PER_SALON = 30;
    static final long MAX_VIDEO_BYTES = 25L * 1024 * 1024;
    public static final String MEDIA_PREFIX = "/api/public/salons/story-media/";

    private final JdbcTemplate jdbc;
    private final ImageStorage images;

    public StoriesService(JdbcTemplate jdbc, ImageStorage images) {
        this.jdbc = jdbc;
        this.images = images;
    }

    private static final String ACTIVE = "s.deleted_at IS NULL AND s.expires_at > NOW()";

    private Map<String, Object> item(java.sql.ResultSet rs, boolean own) throws java.sql.SQLException {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", rs.getObject("pid", UUID.class).toString());
        String kind = rs.getString("kind");
        m.put("kind", kind);
        m.put("url", "VIDEO".equals(kind) ? MEDIA_PREFIX + rs.getString("video_name")
                : ImageStorage.urlOf(rs.getObject("upload_id", UUID.class)));
        m.put("caption", rs.getString("caption"));
        m.put("photoTags", rs.getString("photo_tags"));
        m.put("createdAt", rs.getTimestamp("created_at").toLocalDateTime().toString());
        m.put("expiresAt", rs.getTimestamp("expires_at").toLocalDateTime().toString());
        m.put(own ? "viewCount" : "seen", own ? (Object) rs.getInt("views") : (Object) (rs.getInt("seen") > 0));
        return m;
    }

    // --------------------------------------------------------------- salon side

    public List<Map<String, Object>> listOwn(long businessId) {
        return jdbc.query("SELECT s.public_id AS pid, s.kind, s.video_name, s.upload_id, s.caption, s.photo_tags, s.created_at, s.expires_at,"
                + " (SELECT COUNT(*) FROM salon_story_views v WHERE v.story_id = s.id) AS views"
                + " FROM salon_stories s WHERE s.business_id = ? AND " + ACTIVE + " ORDER BY s.created_at DESC",
                (rs, i) -> item(rs, true), businessId);
    }

    @Transactional
    public Map<String, Object> createPhoto(long businessId, long userId, String upload, String caption, String photoTags) {
        UUID up = images.requireOwned(userId, ImageStorage.Purpose.LOOK, List.of(upload == null ? "" : upload)).get(0);
        return insert(businessId, "PHOTO", up, null, caption, photoTags);
    }

    @Transactional
    public Map<String, Object> createFromBytes(long businessId, long userId, byte[] data, String caption, String photoTags) {
        if (data == null || data.length == 0) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Missing file");
        if (isImage(data)) {
            ImageStorage.Stored s = images.store(userId, ImageStorage.Purpose.LOOK, data);
            return insert(businessId, "PHOTO", s.id(), null, caption, photoTags);
        }
        if (data.length > MAX_VIDEO_BYTES) {
            throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "A story video can be up to 25 MB.");
        }
        String ext = videoExt(data);
        if (ext == null) throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "Use a JPEG, PNG, MP4 or WebM file.");
        String name = UUID.randomUUID() + "." + ext;
        try {
            Path dir = images.mediaDir("stories");
            Files.createDirectories(dir);
            Files.write(dir.resolve(name), data);
        } catch (IOException e) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "The video could not be saved.");
        }
        return insert(businessId, "VIDEO", null, name, caption, photoTags);
    }

    private Map<String, Object> insert(long businessId, String kind, UUID upload, String video, String caption, String photoTags) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM salon_stories s WHERE s.business_id = ? AND " + ACTIVE,
                Integer.class, businessId);
        if (n != null && n >= MAX_ACTIVE_PER_SALON) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "A salon can have up to " + MAX_ACTIVE_PER_SALON + " active stories.");
        }
        String cap = caption == null ? null : caption.trim();
        if (cap != null && cap.length() > 200) cap = cap.substring(0, 200);
        if (cap != null && cap.isEmpty()) cap = null;
        UUID pid = jdbc.queryForObject("INSERT INTO salon_stories (business_id, kind, upload_id, video_name, caption, photo_tags, expires_at)"
                + " VALUES (?, ?, ?, ?, ?, ?, NOW() + INTERVAL '24 hours') RETURNING public_id", UUID.class,
                businessId, kind, upload, video, cap, LooksService.cleanPhotoTags(photoTags));
        return jdbc.query("SELECT s.public_id AS pid, s.kind, s.video_name, s.upload_id, s.caption, s.photo_tags, s.created_at, s.expires_at, 0 AS views"
                + " FROM salon_stories s WHERE s.public_id = ?", (rs, i) -> item(rs, true), pid).get(0);
    }

    @Transactional
    public void delete(long businessId, UUID storyId) {
        List<Map<String, Object>> row = jdbc.queryForList("SELECT video_name, upload_id FROM salon_stories"
                + " WHERE public_id = ? AND business_id = ? AND deleted_at IS NULL", storyId, businessId);
        if (row.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        jdbc.update("UPDATE salon_stories SET deleted_at = NOW() WHERE public_id = ? AND business_id = ?", storyId, businessId);
        Object v = row.get(0).get("video_name");
        if (v != null) {
            try {
                Files.deleteIfExists(images.mediaDir("stories").resolve(v.toString()));
            } catch (IOException e) {
                // a leftover file is harmless; the row is gone from every read
            }
        }
        Object up = row.get(0).get("upload_id");
        if (up != null) images.delete((UUID) up);
    }

    // --------------------------------------------------------------- public / customer

    /** Salon rings with their active items. {@code userId} null = anonymous (seen is always false). Unseen rings first. */
    public List<Map<String, Object>> rings(Long userId, Integer limit) {
        return rings(userId, limit, java.util.Set.of());
    }

    /** Same, without the salons this customer blocked (Guideline 1.2). */
    public List<Map<String, Object>> rings(Long userId, Integer limit, java.util.Set<Long> hiddenSalons) {
        int n = limit == null ? 20 : Math.max(1, Math.min(limit, 50));
        Map<Long, Map<String, Object>> byBiz = new LinkedHashMap<>();
        jdbc.query("SELECT b.id AS bid, b.public_id AS bpid, b.name, b.public_code, b.logo_url, b.cover_image_url,"
                + " s.public_id AS pid, s.kind, s.video_name, s.upload_id, s.caption, s.photo_tags, s.created_at, s.expires_at,"
                + " (SELECT COUNT(*) FROM salon_story_views v WHERE v.story_id = s.id AND v.user_id = ?) AS seen"
                + " FROM salon_stories s JOIN businesses b ON b.id = s.business_id"
                + " WHERE " + ACTIVE + " AND " + LooksService.LISTED + " ORDER BY s.created_at ASC",
                (org.springframework.jdbc.core.RowCallbackHandler) rs -> {
                    long bid = rs.getLong("bid");
                    Map<String, Object> ring = byBiz.computeIfAbsent(bid, k -> {
                        Map<String, Object> m = new LinkedHashMap<>();
                        try {
                            m.put("salonId", rs.getObject("bpid", UUID.class).toString());
                            m.put("name", rs.getString("name"));
                            String code = rs.getString("public_code");
                            m.put("salonSlug", code == null ? null : SalonSlugs.slug(rs.getString("name"), code));
                            m.put("logoUrl", rs.getString("logo_url"));
                            m.put("coverUrl", rs.getString("cover_image_url"));
                        } catch (java.sql.SQLException e) {
                            throw new IllegalStateException(e);
                        }
                        m.put("items", new ArrayList<Map<String, Object>>());
                        return m;
                    });
                    @SuppressWarnings("unchecked")
                    List<Map<String, Object>> items = (List<Map<String, Object>>) ring.get("items");
                    try {
                        Map<String, Object> it = item(rs, false);
                        items.add(it);
                    } catch (java.sql.SQLException e) {
                        throw new IllegalStateException(e);
                    }
                }, userId == null ? -1L : userId);
        byBiz.keySet().removeAll(hiddenSalons);
        List<Map<String, Object>> out = new ArrayList<>(byBiz.values());
        for (Map<String, Object> r : out) {
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> items = (List<Map<String, Object>>) r.get("items");
            r.put("latestAt", items.get(items.size() - 1).get("createdAt"));
            r.put("seenByMe", userId != null && items.stream().allMatch(i -> Boolean.TRUE.equals(i.get("seen"))));
        }
        out.sort((a, b) -> {
            boolean sa = Boolean.TRUE.equals(a.get("seenByMe")), sb = Boolean.TRUE.equals(b.get("seenByMe"));
            if (sa != sb) return sa ? 1 : -1;
            return String.valueOf(b.get("latestAt")).compareTo(String.valueOf(a.get("latestAt")));
        });
        return out.size() > n ? out.subList(0, n) : out;
    }

    /** Counts one view per customer per story. */
    @Transactional
    public void markSeen(long userId, UUID storyId) {
        Long id = jdbc.query("SELECT s.id FROM salon_stories s WHERE s.public_id = ? AND " + ACTIVE,
                rs -> rs.next() ? rs.getLong(1) : null, storyId);
        if (id == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        jdbc.update("INSERT INTO salon_story_views (story_id, user_id) VALUES (?, ?) ON CONFLICT DO NOTHING", id, userId);
    }

    /** The video file behind a public name, if it is still an active story of a listed salon. */
    public java.util.Optional<Path> videoFile(String name) {
        if (name == null || !name.matches("[0-9a-fA-F-]{36}\\.(mp4|webm)")) return java.util.Optional.empty();
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM salon_stories s JOIN businesses b ON b.id = s.business_id"
                + " WHERE s.video_name = ? AND " + ACTIVE + " AND " + LooksService.LISTED, Integer.class, name);
        if (n == null || n == 0) return java.util.Optional.empty();
        Path f = images.mediaDir("stories").resolve(name).normalize();
        return Files.isRegularFile(f) && f.startsWith(images.mediaDir("stories")) ? java.util.Optional.of(f) : java.util.Optional.empty();
    }

    private static boolean isImage(byte[] b) {
        boolean jpeg = b.length > 3 && (b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xD8 && (b[2] & 0xFF) == 0xFF;
        boolean png = b.length > 8 && (b[0] & 0xFF) == 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G';
        return jpeg || png;
    }

    private static String videoExt(byte[] b) {
        if (b.length > 12 && b[4] == 'f' && b[5] == 't' && b[6] == 'y' && b[7] == 'p') return "mp4";
        if (b.length > 4 && (b[0] & 0xFF) == 0x1A && (b[1] & 0xFF) == 0x45 && (b[2] & 0xFF) == 0xDF && (b[3] & 0xFF) == 0xA3) return "webm";
        return null;
    }
}
