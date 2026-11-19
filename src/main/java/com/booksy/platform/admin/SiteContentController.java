package com.booksy.platform.admin;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

/** Admin editing (ADMIN only) and the public read the website uses. */
@RestController
public class SiteContentController {

    private final SiteContentService content;

    public SiteContentController(SiteContentService content) {
        this.content = content;
    }

    /** Short cache: an edit reaches the site within about a minute. */
    @GetMapping("/api/public/content")
    public ResponseEntity<List<Map<String, Object>>> publicContent(@RequestParam(required = false) String kind,
            @RequestParam(required = false) String locale, @RequestParam(required = false) String slug) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.maxAge(java.time.Duration.ofSeconds(30)).cachePublic())
                .body(content.publicView(kind, locale, slug));
    }

    @GetMapping("/api/admin/content")
    @PreAuthorize("hasRole('ADMIN')")
    public List<Map<String, Object>> list(@RequestParam(required = false) String kind,
            @RequestParam(required = false) String locale) {
        return content.list(kind, locale);
    }

    @PostMapping("/api/admin/content")
    @PreAuthorize("hasRole('ADMIN')")
    public Map<String, Object> create(Authentication auth, @RequestBody Map<String, Object> body) {
        return content.create(actor(auth), body);
    }

    @PutMapping("/api/admin/content/{id}")
    @PreAuthorize("hasRole('ADMIN')")
    public Map<String, Object> update(Authentication auth, @PathVariable UUID id, @RequestBody Map<String, Object> body) {
        return content.update(actor(auth), id, body);
    }

    @DeleteMapping("/api/admin/content/{id}")
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<Void> delete(Authentication auth, @PathVariable UUID id) {
        content.delete(actor(auth), id);
        return ResponseEntity.noContent().build();
    }

    private static String actor(Authentication auth) {
        return auth == null || auth.getName() == null ? "unknown" : auth.getName();
    }
}
