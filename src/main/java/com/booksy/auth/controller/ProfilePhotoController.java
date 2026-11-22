package com.booksy.auth.controller;

import java.util.Map;
import java.util.UUID;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.platform.storage.ImageStorage;

/** The caller's own profile photo. The owner is always the JWT subject, never an id from the request. */
@RestController
@RequiredArgsConstructor
public class ProfilePhotoController {

    static final long MAX_BYTES = 5L * 1024 * 1024;

    private final ImageStorage images;
    private final JdbcTemplate jdbc;

    @PostMapping(value = "/api/auth/me/photo", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Object> set(Authentication auth, @RequestParam("file") MultipartFile file) throws java.io.IOException {
        long userId = userId(auth);
        if (file.isEmpty() || file.getSize() > MAX_BYTES) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The photo must be a jpeg or png up to 5 MB.");
        }
        String type = file.getContentType() == null ? "" : file.getContentType().toLowerCase();
        if (!type.equals("image/jpeg") && !type.equals("image/png")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The photo must be a jpeg or png up to 5 MB.");
        }
        ImageStorage.Stored s = images.store(userId, ImageStorage.Purpose.AVATAR, file.getBytes());
        String old = jdbc.query("SELECT photo_url FROM users WHERE id = ?", rs -> rs.next() ? rs.getString(1) : null, userId);
        jdbc.update("UPDATE users SET photo_url = ?, updated_at = NOW() WHERE id = ?", s.url(), userId);
        dropUpload(old, userId);
        return Map.of("photoUrl", s.url());
    }

    @DeleteMapping("/api/auth/me/photo")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void remove(Authentication auth) {
        long userId = userId(auth);
        String old = jdbc.query("SELECT photo_url FROM users WHERE id = ?", rs -> rs.next() ? rs.getString(1) : null, userId);
        jdbc.update("UPDATE users SET photo_url = NULL, updated_at = NOW() WHERE id = ?", userId);
        dropUpload(old, userId);
    }

    /** Only deletes an upload this user owns, so a stored URL can never point at someone else's file. */
    private void dropUpload(String url, long userId) {
        UUID id = ImageStorage.uploadIdOf(url);
        if (id == null) return;
        Long owner = jdbc.query("SELECT owner_user_id FROM uploads WHERE id = ?", rs -> rs.next() ? rs.getLong(1) : null, id);
        if (owner != null && owner == userId) images.delete(id);
    }

    private long userId(Authentication auth) {
        if (auth == null) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        Long id = jdbc.query("SELECT id FROM users WHERE LOWER(email) = LOWER(?)",
                rs -> rs.next() ? rs.getLong(1) : null, auth.getName());
        if (id == null) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        return id;
    }
}
