package com.booksy.looks.controller;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.booksy.looks.service.LooksService;
import com.booksy.moderation.api.CustomerBlocksApi;
import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.PublicIdKind;

/** Public Looks feed, per-salon looks, highlights and the stories rail. Approved content only. */
@RestController
@RequestMapping("/api/public")
public class PublicLooksController {

    private final LooksService looks;
    private final CustomerBlocksApi blocks;

    public PublicLooksController(LooksService looks) {
        this(looks, CustomerBlocksApi.none());
    }

    /** A signed-in caller (optional bearer token on these public routes) never sees salons they blocked. */
    @Autowired
    public PublicLooksController(LooksService looks, CustomerBlocksApi blocks) {
        this.looks = looks;
        this.blocks = blocks;
    }

    private java.util.Set<Long> hidden(Authentication auth) {
        return blocks.forPrincipal(auth == null ? null : auth.getName()).salons();
    }

    /** mode = forYou | nearby | trend (feed = alias used by the app: forYou | nearby | trending). */
    @GetMapping("/looks")
    public Map<String, Object> feed(@RequestParam(required = false) String mode, @RequestParam(required = false) String feed,
            @RequestParam(required = false) String category, @RequestParam(required = false) Double lat,
            @RequestParam(required = false) Double lng, @RequestParam(required = false) Integer limit,
            @RequestParam(required = false) String cursor, Authentication auth) {
        return looks.feed(mode != null && !mode.isBlank() ? mode : feed, category, lat, lng, limit, cursor, hidden(auth));
    }

    /** The most-booked look of the last 7 days; 200 with the JSON {@code null} when no look was booked. */
    @GetMapping("/looks/weekly-top")
    public ResponseEntity<Object> weeklyTop(Authentication auth) {
        Map<String, Object> top = looks.weeklyTop(hidden(auth));
        if (top != null) return ResponseEntity.ok(top);
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).body("null");
    }

    @GetMapping("/looks/{id}")
    public Map<String, Object> one(@PathVariable UUID id) {
        return looks.one(id);
    }

    @GetMapping("/studios/{studioId}/looks")
    public Map<String, Object> studioLooks(@PathVariable @IdOf(PublicIdKind.BUSINESS) long studioId,
            @RequestParam(required = false) Integer limit, @RequestParam(required = false) String cursor) {
        return looks.ofStudio(studioId, limit, cursor);
    }

    @GetMapping("/studios/{studioId}/highlights")
    public List<Map<String, Object>> highlights(@PathVariable @IdOf(PublicIdKind.BUSINESS) long studioId) {
        return looks.highlights(studioId);
    }

    @GetMapping("/stories")
    public List<Map<String, Object>> stories(@RequestParam(required = false) Integer limit, Authentication auth) {
        return looks.stories(limit, hidden(auth));
    }
}
