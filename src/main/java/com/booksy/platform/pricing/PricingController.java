package com.booksy.platform.pricing;

import java.util.Map;

import com.fasterxml.jackson.databind.JsonNode;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
public class PricingController {

    private final PricingService pricing;

    /** Public, visible plans only. Short cache: admin edits show up within a minute. */
    @GetMapping("/api/public/pricing")
    public ResponseEntity<Map<String, Object>> publicPricing(
            @RequestParam(required = false) String country,
            @RequestParam(required = false) String locale) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.maxAge(java.time.Duration.ofSeconds(30)).cachePublic())
                .body(pricing.publicView(country, locale));
    }

    @GetMapping("/api/admin/pricing")
    @PreAuthorize("hasRole('ADMIN')")
    public Map<String, Object> adminPricing() {
        return pricing.adminView();
    }

    @PutMapping("/api/admin/pricing")
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<Void> save(Authentication auth, @RequestBody JsonNode config) {
        pricing.save(auth == null ? "unknown" : auth.getName(), config);
        return ResponseEntity.noContent().build();
    }
}
