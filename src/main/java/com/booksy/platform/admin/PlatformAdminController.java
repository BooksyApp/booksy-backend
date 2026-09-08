package com.booksy.platform.admin;

import java.util.List;
import java.util.Map;

import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * The platform back office.
 *
 * ADMIN only, twice over: SecurityConfig gates the whole /api/admin/** prefix, and every
 * method carries the check as well. Two locks on the one surface in this system that can
 * read across tenants is not paranoia — a routing mistake in one file should not be
 * enough to expose every salon's books.
 */
@RestController
@RequestMapping("/api/admin")
@RequiredArgsConstructor
@PreAuthorize("hasRole('ADMIN')")
public class PlatformAdminController {

    private final PlatformAdminService admin;

    @GetMapping("/overview")
    public Map<String, Object> overview() {
        return admin.overview();
    }

    // ----- countries and currency -----

    @GetMapping("/countries")
    public List<Map<String, Object>> countries() {
        return admin.countries();
    }

    @PostMapping("/countries")
    public Map<String, Object> upsertCountry(@RequestBody Map<String, Object> body) {
        return admin.upsertCountry(body);
    }

    @PutMapping("/countries/{code}/active")
    public ResponseEntity<Void> setCountryActive(@PathVariable String code,
                                                 @RequestBody Map<String, Object> body) {
        admin.setCountryActive(code, Boolean.TRUE.equals(body.get("active")));
        return ResponseEntity.noContent().build();
    }

    // ----- businesses -----

    @GetMapping("/businesses")
    public List<Map<String, Object>> businesses(@RequestParam(required = false) String query,
                                                @RequestParam(required = false) String country,
                                                @RequestParam(required = false) String status) {
        return admin.businesses(query, country, status);
    }

    @GetMapping("/businesses/{id}")
    public Map<String, Object> business(@PathVariable long id) {
        return admin.business(id);
    }

    @PutMapping("/businesses/{id}/suspended")
    public ResponseEntity<Void> setSuspended(@PathVariable long id, @RequestBody Map<String, Object> body) {
        admin.setBusinessSuspended(id, Boolean.TRUE.equals(body.get("suspended")),
                body.get("reason") == null ? null : String.valueOf(body.get("reason")));
        return ResponseEntity.noContent().build();
    }

    @PutMapping("/businesses/{id}/country")
    public ResponseEntity<Void> setCountry(@PathVariable long id, @RequestBody Map<String, Object> body) {
        admin.setBusinessCountry(id, String.valueOf(body.get("countryCode")));
        return ResponseEntity.noContent().build();
    }

    // ----- customers -----

    @GetMapping("/customers")
    public List<Map<String, Object>> customers(@RequestParam(required = false) String query) {
        return admin.customers(query);
    }

    @PutMapping("/customers/{id}/active")
    public ResponseEntity<Void> setCustomerActive(@PathVariable long id, @RequestBody Map<String, Object> body) {
        admin.setCustomerActive(id, Boolean.TRUE.equals(body.get("active")));
        return ResponseEntity.noContent().build();
    }
}
