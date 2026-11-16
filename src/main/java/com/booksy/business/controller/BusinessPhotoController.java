package com.booksy.business.controller;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.IdsOut;
import com.booksy.platform.ids.api.PublicIdKind;
import com.booksy.platform.storage.ImageStorage;

/**
 * A salon's photo gallery, shown on its public page. Upload first (POST /api/uploads,
 * purpose BUSINESS_PHOTO), then add it here. The tenant filter limits these to the salon's
 * owner and team members whose role has SETTINGS.
 */
@RestController
@IdsOut(PublicIdKind.BUSINESS_PHOTO)
public class BusinessPhotoController {

    static final int MAX_PHOTOS = 12;

    private final JdbcTemplate jdbc;
    private final ImageStorage images;

    public BusinessPhotoController(JdbcTemplate jdbc, ImageStorage images) {
        this.jdbc = jdbc;
        this.images = images;
    }

    @GetMapping("/api/businesses/{businessId}/photos")
    public List<Map<String, Object>> list(@PathVariable long businessId) {
        return jdbc.query("SELECT id, upload_id FROM business_photos WHERE business_id = ? ORDER BY position, id",
                (rs, i) -> Map.<String, Object>of("id", rs.getLong(1),
                        "url", ImageStorage.urlOf(rs.getObject(2, UUID.class))), businessId);
    }

    public record AddPhoto(String upload) {}

    @PostMapping("/api/businesses/{businessId}/photos")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Object> add(@PathVariable long businessId, @RequestBody AddPhoto body, Authentication auth) {
        Long userId = jdbc.query("SELECT id FROM users WHERE LOWER(email) = LOWER(?)",
                rs -> rs.next() ? rs.getLong(1) : null, auth == null ? "" : auth.getName());
        if (userId == null) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        UUID upload = images.requireOwned(userId, ImageStorage.Purpose.BUSINESS_PHOTO,
                List.of(body == null || body.upload() == null ? "" : body.upload())).get(0);
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM business_photos WHERE business_id = ?",
                Integer.class, businessId);
        if (count != null && count >= MAX_PHOTOS) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "A salon can show up to " + MAX_PHOTOS + " photos. Remove one first.");
        }
        Long id = jdbc.queryForObject("INSERT INTO business_photos (business_id, upload_id, position) "
                + "VALUES (?, ?, (SELECT COALESCE(MAX(position), -1) + 1 FROM business_photos WHERE business_id = ?)) "
                + "ON CONFLICT (business_id, upload_id) DO UPDATE SET position = business_photos.position RETURNING id",
                Long.class, businessId, upload, businessId);
        return Map.of("id", id, "url", ImageStorage.urlOf(upload));
    }

    @DeleteMapping("/api/businesses/{businessId}/photos/{photoId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void remove(@PathVariable long businessId, @PathVariable @IdOf(PublicIdKind.BUSINESS_PHOTO) long photoId) {
        if (jdbc.update("DELETE FROM business_photos WHERE id = ? AND business_id = ?", photoId, businessId) == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Photo not found");
        }
    }
}
