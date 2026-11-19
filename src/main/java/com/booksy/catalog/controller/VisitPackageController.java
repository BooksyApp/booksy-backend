package com.booksy.catalog.controller;

import java.util.List;
import java.util.Map;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.catalog.service.VisitPackageService;
import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.IdRefs;
import com.booksy.platform.ids.api.PublicIdKind;
import com.booksy.platform.ids.api.PublicIds;

/**
 * FG-W3-01: package services (several specialists in one visit, bridal / group packages).
 * Ids go out and come in as public UUIDs; the response is built with them already, so this
 * controller carries no id-rewriting annotations.
 */
@RestController
@RequiredArgsConstructor
public class VisitPackageController {

    private final VisitPackageService packages;
    private final PublicIds publicIds;

    /** Hub: every package of the salon. */
    @GetMapping("/api/services/business/{businessId}/packages")
    public List<Map<String, Object>> list(@PathVariable Long businessId) {
        return packages.forBusiness(businessId, false);
    }

    /** Hub: one service's package definition; 404 when it is an ordinary service. */
    @GetMapping("/api/services/{serviceId}/package")
    public Map<String, Object> get(@PathVariable @IdOf(PublicIdKind.SERVICE) Long serviceId,
                                   @RequestParam String businessId) {
        Map<String, Object> p = packages.get(IdRefs.toId(publicIds, PublicIdKind.BUSINESS, businessId), serviceId);
        if (p == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Not a package");
        return p;
    }

    /** Hub: set the steps (empty or missing {@code steps} turns it back into an ordinary service). */
    @PutMapping("/api/services/{serviceId}/package")
    public Map<String, Object> save(@PathVariable @IdOf(PublicIdKind.SERVICE) Long serviceId,
                                    @RequestBody Map<String, Object> body) {
        Object raw = body.get("businessId");
        if (raw == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "businessId is required");
        long businessId = IdRefs.toId(publicIds, PublicIdKind.BUSINESS, raw);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> steps = body.get("steps") instanceof List<?> l ? (List<Map<String, Object>>) l : null;
        Integer party = body.get("maxPartySize") instanceof Number n ? n.intValue() : null;
        Map<String, Object> saved = packages.save(businessId, serviceId, party, steps);
        return saved == null ? Map.of("serviceId", publicIds.toPublic(PublicIdKind.SERVICE, serviceId), "steps", List.of())
                : saved;
    }

    /** Customer sites: the packages a salon sells (bookable ones only). */
    @GetMapping("/api/public/studios/{studioId}/packages")
    public List<Map<String, Object>> publicList(@PathVariable @IdOf(PublicIdKind.BUSINESS) Long studioId) {
        return packages.forBusiness(studioId, true);
    }
}
