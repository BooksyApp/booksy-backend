package com.booksy.platform.admin;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.platform.storage.ImageStorage;

/**
 * Photo moderation. Anyone signed in can upload (reviews, staff portraits, salon galleries),
 * and those photos are shown on public pages, so the platform needs a way to see what came
 * in and take a picture down wherever it is used.
 */
@Service
public class PlatformMediaService {

    private final JdbcTemplate jdbc;
    private final ImageStorage images;
    private final PlatformAdminService admin;

    public PlatformMediaService(JdbcTemplate jdbc, ImageStorage images, PlatformAdminService admin) {
        this.jdbc = jdbc;
        this.images = images;
        this.admin = admin;
    }

    /** Newest first, each with who uploaded it and where it is shown now. */
    public List<Map<String, Object>> recent(String purpose, int limit) {
        int n = Math.max(1, Math.min(limit, 200));
        String filter = purpose == null || purpose.isBlank() ? "" : "WHERE u.purpose = ? ";
        String sql = "SELECT u.id, u.purpose, u.created_at, u.width, u.height, "
                + "us.email AS uploader_email, TRIM(CONCAT_WS(' ', us.first_name, us.last_name)) AS uploader_name, "
                + "(SELECT b.name FROM business_photos bp JOIN businesses b ON b.id = bp.business_id "
                + "   WHERE bp.upload_id = u.id LIMIT 1) AS gallery_of, "
                + "(SELECT r.business_id FROM review_photos rp JOIN reviews r ON r.id = rp.review_id "
                + "   WHERE rp.upload_id = u.id LIMIT 1) AS review_business_id, "
                + "(SELECT s.name FROM staff s WHERE s.avatar_url = '" + ImageStorage.URL_PREFIX + "' || u.id || '.jpg' LIMIT 1) AS staff_name, "
                + "(SELECT b.name FROM businesses b WHERE b.cover_image_url = '" + ImageStorage.URL_PREFIX + "' || u.id || '.jpg' "
                + "   OR b.logo_url = '" + ImageStorage.URL_PREFIX + "' || u.id || '.jpg' LIMIT 1) AS brand_of "
                + "FROM uploads u LEFT JOIN users us ON us.id = u.owner_user_id "
                + filter + "ORDER BY u.created_at DESC LIMIT " + n;
        List<Map<String, Object>> rows = filter.isEmpty()
                ? jdbc.queryForList(sql)
                : jdbc.queryForList(sql, purpose.trim().toUpperCase());
        for (Map<String, Object> r : rows) {
            r.put("url", ImageStorage.urlOf((UUID) r.get("id")));
            r.put("in_use", r.get("gallery_of") != null || r.get("review_business_id") != null
                    || r.get("staff_name") != null || r.get("brand_of") != null);
        }
        return rows;
    }

    /** Take a photo down everywhere: gallery, review, staff portrait, salon cover/logo. */
    @Transactional
    public void remove(String actor, UUID id, String reason) {
        String url = ImageStorage.urlOf(id);
        jdbc.update("UPDATE staff SET avatar_url = NULL WHERE avatar_url = ?", url);
        jdbc.update("UPDATE businesses SET cover_image_url = NULL WHERE cover_image_url = ?", url);
        jdbc.update("UPDATE businesses SET logo_url = NULL WHERE logo_url = ?", url);
        jdbc.update("UPDATE clients SET avatar_url = NULL WHERE avatar_url = ?", url);
        if (!images.delete(id)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Photo not found");
        }
        admin.audit(actor, "upload.remove", "upload", id.toString(), reason == null ? "" : reason);
    }
}
