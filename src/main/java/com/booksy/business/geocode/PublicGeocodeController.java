package com.booksy.business.geocode;

import java.util.List;
import java.util.Map;

import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** salon-hub #56: the address autocomplete on the signup wizard. */
@RestController
@RequestMapping("/api/public/geocode")
@RequiredArgsConstructor
public class PublicGeocodeController {

    private final GeocodeService geocode;

    /** Address candidates for a free-text query. Empty list for a query that is too short. */
    @GetMapping
    public List<Map<String, Object>> search(@RequestParam("q") String q) {
        return geocode.search(q);
    }

    /** Reverse lookup for the map pin: coordinates in, address out. */
    @GetMapping("/reverse")
    public Map<String, Object> reverse(@RequestParam("lat") double lat, @RequestParam("lon") double lon) {
        return geocode.reverse(lat, lon);
    }
}
