package com.booksy.integration.controller;

import java.util.List;
import java.util.Map;

import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.business.api.SalonSlugs;
import com.booksy.integration.service.IntegrationCatalogService;
import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.PublicIdKind;
import com.booksy.platform.settings.IntegrationSwitches;

/** The integrations marketplace: the owner's cards, the admin's global switches, the public page's tracking ids. */
@RestController
public class IntegrationCatalogController {

    private final IntegrationCatalogService catalog;
    private final IntegrationSwitches switches;
    private final SalonSlugs slugs;

    public IntegrationCatalogController(IntegrationCatalogService catalog, IntegrationSwitches switches, SalonSlugs slugs) {
        this.catalog = catalog;
        this.switches = switches;
        this.slugs = slugs;
    }

    public record TrackingRequest(String metaPixelId, String gaMeasurementId) {}

    public record SwitchRequest(Boolean enabled) {}

    @GetMapping("/api/businesses/{businessId}/integrations")
    public Map<String, Object> list(@PathVariable @IdOf(PublicIdKind.BUSINESS) long businessId) {
        return catalog.catalog(businessId);
    }

    @PutMapping("/api/businesses/{businessId}/integrations/tracking")
    public Map<String, Object> saveTracking(@PathVariable @IdOf(PublicIdKind.BUSINESS) long businessId,
            @RequestBody TrackingRequest body) {
        return catalog.saveTracking(businessId, body.metaPixelId(), body.gaMeasurementId());
    }

    /** Public: the ids the web loads for a visitor who accepted cookies. Blank when none, or switched off. */
    @GetMapping("/api/public/integrations/{ref}/tracking")
    public ResponseEntity<Map<String, Object>> publicTracking(@PathVariable String ref) {
        Long id = slugs.resolve(ref).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        return ResponseEntity.ok().cacheControl(CacheControl.noCache()).body(catalog.publicTracking(id));
    }

    @GetMapping("/api/admin/integration-switches")
    @PreAuthorize("hasRole('ADMIN')")
    public List<Map<String, Object>> adminList() {
        return catalog.adminList();
    }

    @PutMapping("/api/admin/integration-switches/{key}")
    @PreAuthorize("hasRole('ADMIN')")
    public List<Map<String, Object>> adminSet(Authentication auth, @PathVariable String key, @RequestBody SwitchRequest body) {
        if (!IntegrationSwitches.KEYS.contains(key) || body.enabled() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown integration");
        }
        switches.set(auth == null ? "unknown" : auth.getName(), key, body.enabled());
        return catalog.adminList();
    }
}
