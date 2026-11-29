package com.booksy.business.controller;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.business.dto.PublicStudioDto;
import com.booksy.business.service.SalonDiscoveryService;
import com.booksy.moderation.api.CustomerBlocksApi;
import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.IdRef;
import com.booksy.platform.ids.api.IdsOut;
import com.booksy.platform.ids.api.PublicIdKind;
import com.booksy.platform.ids.api.PublicIds;

/** New discovery reads (next free slots, trending, gallery, frequently-booked-with, recommendations). All GET. */
@RestController
public class SalonDiscoveryController {

    private final SalonDiscoveryService discovery;
    private final PublicIds publicIds;
    private final CustomerBlocksApi blocks;

    public SalonDiscoveryController(SalonDiscoveryService discovery, PublicIds publicIds, CustomerBlocksApi blocks) {
        this.discovery = discovery;
        this.publicIds = publicIds;
        this.blocks = blocks;
    }

    /** The next free start times of one salon. */
    @GetMapping("/api/public/studios/{studioId}/next-free-slots")
    public Map<String, Object> nextFreeSlots(@PathVariable @IdOf(PublicIdKind.BUSINESS) long studioId,
            @RequestParam(defaultValue = "3") int limit) {
        if (!discovery.listed(studioId)) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("slots", discovery.nextFreeSlots(studioId, limit));
        return out;
    }

    /** Several salons at once for the cards: {@code ids=<public id>,<public id>} (max 12) -> {id: [slots]}. */
    @GetMapping("/api/public/salons/next-free-slots")
    public Map<String, List<String>> nextFreeSlotsBatch(@RequestParam String ids, @RequestParam(defaultValue = "3") int limit) {
        Map<String, Long> resolved = new LinkedHashMap<>();
        for (String raw : ids.split(",")) {
            if (resolved.size() >= 12) break;
            IdRef ref = IdRef.parse(raw.trim());
            if (ref == null) continue;
            Long id = ref.isUuid() ? publicIds.find(PublicIdKind.BUSINESS, ref.uuid()).orElse(null) : ref.numeric();
            if (id != null) resolved.put(raw.trim(), id);
        }
        return discovery.nextFreeSlotsFor(resolved, limit);
    }

    @GetMapping("/api/public/salons/trending")
    @IdsOut(PublicIdKind.BUSINESS)
    public List<PublicStudioDto> trending(@RequestParam(required = false) Integer limit) {
        return discovery.trending(limit);
    }

    /** Home campaign blocks, anonymous and read-only: kind = ilk100 | discount | sponsored. */
    @GetMapping("/api/public/salons/campaigns")
    @IdsOut(PublicIdKind.BUSINESS)
    public List<PublicStudioDto> campaigns(@RequestParam String kind, @RequestParam(required = false) Integer limit) {
        return discovery.campaigns(kind, limit);
    }

    /** Showcase order: cover + most photos, then most reviews, then best rating. Salons without photos are left out. */
    @GetMapping("/api/public/salons/showcase")
    @IdsOut(PublicIdKind.BUSINESS)
    public List<PublicStudioDto> showcase(@RequestParam(required = false) Integer limit) {
        return discovery.showcase(limit);
    }

    /** Home page "what customers say": one good recent review per listed salon. */
    @GetMapping("/api/public/salons/featured-reviews")
    public List<Map<String, Object>> featuredReviews(@RequestParam(required = false) Integer limit,
            org.springframework.security.core.Authentication auth) {
        return discovery.featuredReviews(limit, blocks.forPrincipal(auth == null ? null : auth.getName()));
    }

    @GetMapping("/api/public/salons/{studioId}/gallery")
    public List<Map<String, Object>> gallery(@PathVariable @IdOf(PublicIdKind.BUSINESS) long studioId,
            @RequestParam(required = false) String category) {
        return discovery.gallery(studioId, category);
    }

    @GetMapping("/api/public/studios/{studioId}/services/{serviceId}/frequently-booked-with")
    public List<Map<String, Object>> frequentlyBookedWith(@PathVariable @IdOf(PublicIdKind.BUSINESS) long studioId,
            @PathVariable String serviceId, @RequestParam(required = false) Integer limit) {
        long sid;
        try {
            sid = publicIds.resolveRef(PublicIdKind.SERVICE, serviceId, studioId);
        } catch (RuntimeException e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        return discovery.frequentlyBookedWith(studioId, sid, limit);
    }

    /** The signed-in customer's picks (customer token). */
    @GetMapping("/api/me/recommendations")
    @IdsOut(PublicIdKind.BUSINESS)
    public List<PublicStudioDto> recommendations(Authentication auth, @RequestParam(required = false) Integer limit) {
        if (auth == null || auth.getName() == null || auth.getName().isBlank()) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        }
        return discovery.recommendations(auth.getName(), limit);
    }
}
