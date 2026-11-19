package com.booksy.integration.controller;

import java.util.Map;

import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import com.booksy.integration.service.WhiteLabelService;
import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.PublicIdKind;

/**
 * White-label domain. Owner side (hub): see the DNS record to create, set the domain, verify, remove.
 * Public side: {@code ask} is the question Caddy puts to us before it asks Let's Encrypt for a
 * certificate (200 = yes, 404 = no), {@code resolve} is how the web maps a Host header to a salon.
 */
@RestController
public class WhiteLabelController {

    private final WhiteLabelService domains;

    public WhiteLabelController(WhiteLabelService domains) {
        this.domains = domains;
    }

    public record DomainRequest(String domain) {}

    @GetMapping("/api/businesses/{businessId}/custom-domain")
    public Map<String, Object> get(@PathVariable @IdOf(PublicIdKind.BUSINESS) long businessId) {
        return domains.view(businessId);
    }

    @PutMapping("/api/businesses/{businessId}/custom-domain")
    public Map<String, Object> set(@PathVariable @IdOf(PublicIdKind.BUSINESS) long businessId,
            @RequestBody DomainRequest body) {
        return domains.setDomain(businessId, body.domain());
    }

    @PostMapping("/api/businesses/{businessId}/custom-domain/verify")
    public Map<String, Object> verify(@PathVariable @IdOf(PublicIdKind.BUSINESS) long businessId) {
        return domains.verify(businessId);
    }

    @DeleteMapping("/api/businesses/{businessId}/custom-domain")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void remove(@PathVariable @IdOf(PublicIdKind.BUSINESS) long businessId) {
        domains.remove(businessId);
    }

    @GetMapping("/api/public/white-label/ask")
    public ResponseEntity<Void> ask(@RequestParam(name = "domain", required = false) String domain) {
        return domains.allowed(domain) ? ResponseEntity.ok().build() : ResponseEntity.notFound().build();
    }

    @GetMapping("/api/public/white-label/resolve")
    public ResponseEntity<Map<String, Object>> resolve(@RequestParam(name = "host", required = false) String host) {
        return domains.resolve(host)
                .map(m -> ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(m))
                .orElseGet(() -> ResponseEntity.notFound().build());
    }
}
