package com.booksy.catalog.controller;

import java.util.List;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.catalog.dto.CentralPushRequest;
import com.booksy.catalog.service.CentralCatalogService;
import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.IdsOut;
import com.booksy.platform.ids.api.PublicIdKind;

/**
 * FG-W5-10: the owner's central service and price list. Owner-only (TeamPermissions). The
 * caller is the verified X-User-Id; the source salon is ?businessId=, checked by the tenant
 * filter and by ownership in the service.
 */
@RestController
@RequestMapping("/api/catalog/central")
public class CentralCatalogController {

    private final CentralCatalogService central;

    public CentralCatalogController(CentralCatalogService central) {
        this.central = central;
    }

    /** What a push would do, salon by salon and service by service. Changes nothing. */
    @PostMapping("/preview")
    @IdsOut(value = PublicIdKind.BUSINESS, keys = {
            @IdsOut.Key(name = "serviceId", kind = PublicIdKind.SERVICE),
            @IdsOut.Key(name = "targetBusinessId", kind = PublicIdKind.BUSINESS)})
    public List<Map<String, Object>> preview(@RequestHeader(value = "X-User-Id", required = false) String userId,
                                             @RequestParam @IdOf(PublicIdKind.BUSINESS) long businessId,
                                             @RequestBody CentralPushRequest body) {
        return central.preview(ownerId(userId), businessId, body);
    }

    /** Applies the same plan as the preview, in one transaction. */
    @PostMapping("/apply")
    @IdsOut(value = PublicIdKind.BUSINESS, keys = {
            @IdsOut.Key(name = "serviceId", kind = PublicIdKind.SERVICE),
            @IdsOut.Key(name = "targetBusinessId", kind = PublicIdKind.BUSINESS)})
    public List<Map<String, Object>> apply(@RequestHeader(value = "X-User-Id", required = false) String userId,
                                           @RequestParam @IdOf(PublicIdKind.BUSINESS) long businessId,
                                           @RequestBody CentralPushRequest body) {
        return central.apply(ownerId(userId), businessId, body);
    }

    private static long ownerId(String userId) {
        if (userId == null || !userId.matches("\\d+")) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        return Long.parseLong(userId);
    }
}
