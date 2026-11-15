package com.booksy.platform.geo;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Where the visitor is, by IP, for first-visit language and market. {@code country} and
 * {@code suggestedLocale} are null when the IP is private or unknown (or the database file
 * is absent); {@code active} says whether that country is one we operate in.
 */
@RestController
public class GeoController {

    private final GeoService geo;

    public GeoController(GeoService geo) {
        this.geo = geo;
    }

    @GetMapping("/api/public/geo")
    public ResponseEntity<GeoService.Geo> geo(HttpServletRequest request) {
        // Per-visitor answer: never let a shared cache serve one visitor's country to another.
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(geo.resolve(request));
    }
}
