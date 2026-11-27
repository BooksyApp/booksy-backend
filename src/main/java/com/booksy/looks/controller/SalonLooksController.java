package com.booksy.looks.controller;

import java.math.BigDecimal;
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
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.looks.service.LooksService;
import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.PublicIdKind;

/**
 * A salon's own looks, in every status. Upload first (POST /api/uploads, purpose LOOK), then
 * attach here; the tenant filter checks the salon in the path. New and edited looks are PENDING
 * until the platform approves them.
 */
@RestController
@RequestMapping("/api/businesses/{businessId}/looks")
public class SalonLooksController {

    private final LooksService looks;
    private final JdbcTemplate jdbc;

    public SalonLooksController(LooksService looks, JdbcTemplate jdbc) {
        this.looks = looks;
        this.jdbc = jdbc;
    }

    /** Whether new posts go public at once (post-moderation). Default false: posts wait for review. */
    @GetMapping("/settings")
    public Map<String, Object> settings(@PathVariable long businessId) {
        return Map.of("autoPublish", looks.autoPublish(businessId));
    }

    public record Settings(Boolean autoPublish) {}

    @PutMapping("/settings")
    public Map<String, Object> setSettings(@PathVariable long businessId, @RequestBody Settings body) {
        looks.setAutoPublish(businessId, body != null && Boolean.TRUE.equals(body.autoPublish()));
        return Map.of("autoPublish", looks.autoPublish(businessId));
    }

    @GetMapping
    public List<Map<String, Object>> list(@PathVariable long businessId) {
        return looks.listOwn(businessId);
    }

    public record AddLook(String upload, String title, @IdOf(PublicIdKind.STAFF) Long staffId,
            @IdOf(PublicIdKind.SERVICE) Long serviceId, BigDecimal priceFrom, List<String> tags, String photoTags) {}

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Object> add(@PathVariable long businessId, @RequestBody AddLook body, Authentication auth) {
        if (body == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Missing body");
        return looks.create(businessId, userId(auth), body.upload(), body.title(), body.staffId(), body.serviceId(),
                body.priceFrom(), body.tags(), body.photoTags());
    }

    public record EditLook(String title, @IdOf(PublicIdKind.STAFF) Long staffId,
            @IdOf(PublicIdKind.SERVICE) Long serviceId, BigDecimal priceFrom, List<String> tags) {}

    @PutMapping("/{lookId}")
    public Map<String, Object> edit(@PathVariable long businessId, @PathVariable UUID lookId, @RequestBody EditLook body) {
        if (body == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Missing body");
        return looks.update(businessId, lookId, body.title(), body.staffId(), body.serviceId(), body.priceFrom(), body.tags());
    }

    @DeleteMapping("/{lookId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable long businessId, @PathVariable UUID lookId) {
        looks.delete(businessId, lookId);
    }

    private long userId(Authentication auth) {
        Long id = jdbc.query("SELECT id FROM users WHERE LOWER(email) = LOWER(?)",
                rs -> rs.next() ? rs.getLong(1) : null, auth == null ? "" : auth.getName());
        if (id == null) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        return id;
    }
}
