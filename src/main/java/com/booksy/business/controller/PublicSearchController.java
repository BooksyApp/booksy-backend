package com.booksy.business.controller;

import java.util.List;
import java.util.Map;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.booksy.business.service.PublicSearchService;

/**
 * Search panel lookups (public; rate-limited by the PUBLIC bucket like every /api/public route).
 * Salon ids are public UUIDs, salons also carry their slug for /salon/{slug} links.
 */
@RestController
@RequestMapping("/api/public")
public class PublicSearchController {

    private final PublicSearchService search;

    public PublicSearchController(PublicSearchService search) {
        this.search = search;
    }

    /** "NƏ" while typing: {q, services:[{name, salonCount}], salons:[{id, slug, name, city, coverImageUrl}]}. */
    @GetMapping("/search/suggest")
    public Map<String, Object> suggest(@RequestParam(defaultValue = "") String q,
            @RequestParam(required = false) String country,
            @RequestParam(defaultValue = "6") int limit) {
        return search.suggest(q, country, limit);
    }

    /** "HARADA": [{city, salonCount, districts:[{name, salonCount}]}], busiest first; 5-minute cache. */
    @GetMapping("/cities")
    public List<Map<String, Object>> cities(@RequestParam(required = false) String country) {
        return search.cities(country);
    }
}
