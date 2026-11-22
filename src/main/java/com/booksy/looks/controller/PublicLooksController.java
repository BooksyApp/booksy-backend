package com.booksy.looks.controller;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.booksy.looks.service.LooksService;
import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.PublicIdKind;

/** Public Looks feed, per-salon looks, highlights and the stories rail. Approved content only. */
@RestController
@RequestMapping("/api/public")
public class PublicLooksController {

    private final LooksService looks;

    public PublicLooksController(LooksService looks) {
        this.looks = looks;
    }

    /** mode = forYou | nearby | trend (feed = alias used by the app: forYou | nearby | trending). */
    @GetMapping("/looks")
    public Map<String, Object> feed(@RequestParam(required = false) String mode, @RequestParam(required = false) String feed,
            @RequestParam(required = false) String category, @RequestParam(required = false) Double lat,
            @RequestParam(required = false) Double lng, @RequestParam(required = false) Integer limit,
            @RequestParam(required = false) String cursor) {
        return looks.feed(mode != null && !mode.isBlank() ? mode : feed, category, lat, lng, limit, cursor);
    }

    @GetMapping("/looks/weekly-top")
    public Map<String, Object> weeklyTop() {
        return looks.weeklyTop();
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
    public List<Map<String, Object>> stories(@RequestParam(required = false) Integer limit) {
        return looks.stories(limit);
    }
}
