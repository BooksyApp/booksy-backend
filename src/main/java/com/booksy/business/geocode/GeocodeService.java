package com.booksy.business.geocode;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.server.ResponseStatusException;

/**
 * salon-hub #56: address lookup used to run straight from the browser against
 * {@code nominatim.openstreetmap.org}, firing on keystrokes from every user's IP.
 * OSM's usage policy caps that at 1 request/second, requires an identifying
 * User-Agent a browser cannot set, and forbids systematic querying — so the first
 * thing to break was signup for whoever shared a blocked address, and
 * {@code canProceedStep3} needs coordinates before it will let anyone register.
 *
 * Routing it through here makes the product one well-behaved client instead of
 * thousands of anonymous ones: one identifying User-Agent, a shared cache so
 * repeated queries never reach the provider, and one place to swap providers
 * without shipping an app release.
 */
@Service
@Slf4j
public class GeocodeService {

    private static final int MIN_QUERY_LENGTH = 3;
    private static final int MAX_RESULTS = 8;

    private final RestClient http;
    private final String contactUserAgent;

    /** Shared across all callers on purpose — a popular address is fetched once. */
    private final Cache<String, List<Map<String, Object>>> cache = Caffeine.newBuilder()
            .maximumSize(5_000)
            .expireAfterWrite(Duration.ofHours(24))
            .build();

    public GeocodeService(
            @Value("${geocode.base-url:https://nominatim.openstreetmap.org}") String baseUrl,
            @Value("${geocode.user-agent:booqi-salon-hub/1.0 (+https://srv1946733.hstgr.cloud)}") String userAgent) {
        this.contactUserAgent = userAgent;
        this.http = RestClient.builder().baseUrl(baseUrl).build();
    }

    /** Coordinates to an address, for the "drop a pin" flow. */
    public Map<String, Object> reverse(double lat, double lon) {
        String key = "r:" + lat + "," + lon;
        List<Map<String, Object>> hit = cache.getIfPresent(key);
        if (hit != null) return hit.isEmpty() ? Map.of() : hit.get(0);
        try {
            Map<String, Object> result = http.get()
                    .uri(uri -> uri.path("/reverse")
                            .queryParam("format", "json")
                            .queryParam("lat", lat)
                            .queryParam("lon", lon)
                            .queryParam("zoom", 18)
                            .queryParam("addressdetails", 1)
                            .build())
                    .header("User-Agent", contactUserAgent)
                    .retrieve()
                    .body(new org.springframework.core.ParameterizedTypeReference<Map<String, Object>>() {});
            Map<String, Object> safe = result == null ? Map.of() : result;
            cache.put(key, safe.isEmpty() ? List.of() : List.of(safe));
            return safe;
        } catch (Exception e) {
            log.warn("Reverse geocode failed for {},{}: {}", lat, lon, e.toString());
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "Address lookup is unavailable — enter the address by hand");
        }
    }

    public List<Map<String, Object>> search(String query) {
        String q = query == null ? "" : query.trim();
        if (q.length() < MIN_QUERY_LENGTH) return List.of();

        String key = q.toLowerCase();
        List<Map<String, Object>> hit = cache.getIfPresent(key);
        if (hit != null) return hit;

        try {
            List<Map<String, Object>> results = http.get()
                    .uri(uri -> uri.path("/search")
                            .queryParam("format", "json")
                            .queryParam("q", q)
                            .queryParam("limit", MAX_RESULTS)
                            .queryParam("addressdetails", 1)
                            .build())
                    // The policy requirement a browser can never satisfy.
                    .header("User-Agent", contactUserAgent)
                    .retrieve()
                    .body(new org.springframework.core.ParameterizedTypeReference<List<Map<String, Object>>>() {});
            List<Map<String, Object>> safe = results == null ? List.of() : results;
            cache.put(key, safe);
            return safe;
        } catch (Exception e) {
            // Signup must not be blocked by a provider outage — the caller falls back to
            // placing the pin by hand. 503 says "try again", not "your input was wrong".
            log.warn("Geocode lookup failed for '{}': {}", q, e.toString());
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "Address lookup is unavailable — place the pin on the map instead");
        }
    }
}
