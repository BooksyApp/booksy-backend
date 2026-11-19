package com.booksy.platform.admin;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

/** Help center: public read (customers and salons) and the back office's editor. */
@RestController
public class HelpArticleController {

    private final HelpArticleService help;

    public HelpArticleController(HelpArticleService help) {
        this.help = help;
    }

    /** GET /api/public/help?audience=customer|salon&locale=az&q=&slug= : published articles only. */
    @GetMapping("/api/public/help")
    public ResponseEntity<List<Map<String, Object>>> publicHelp(@RequestParam String audience,
            @RequestParam(required = false) String locale, @RequestParam(required = false) String q,
            @RequestParam(required = false) String slug) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.maxAge(Duration.ofSeconds(30)).cachePublic())
                .body(help.publicView(audience, locale, q, slug));
    }

    @GetMapping("/api/admin/help")
    @PreAuthorize("hasRole('ADMIN')")
    public List<Map<String, Object>> list(@RequestParam(required = false) String audience,
            @RequestParam(required = false) String locale) {
        return help.list(audience, locale);
    }

    @PostMapping("/api/admin/help")
    @PreAuthorize("hasRole('ADMIN')")
    public Map<String, Object> create(Authentication auth, @RequestBody Map<String, Object> body) {
        return help.create(actor(auth), body);
    }

    @PutMapping("/api/admin/help/{id}")
    @PreAuthorize("hasRole('ADMIN')")
    public Map<String, Object> update(Authentication auth, @PathVariable UUID id, @RequestBody Map<String, Object> body) {
        return help.update(actor(auth), id, body);
    }

    @DeleteMapping("/api/admin/help/{id}")
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<Void> delete(Authentication auth, @PathVariable UUID id) {
        help.delete(actor(auth), id);
        return ResponseEntity.noContent().build();
    }

    private static String actor(Authentication auth) {
        return auth == null || auth.getName() == null ? "unknown" : auth.getName();
    }
}
