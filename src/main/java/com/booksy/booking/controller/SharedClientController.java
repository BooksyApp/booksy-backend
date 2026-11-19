package com.booksy.booking.controller;

import java.util.List;
import java.util.Map;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import com.booksy.booking.service.SharedClientService;
import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.IdsOut;
import com.booksy.platform.ids.api.PublicIdKind;

/** FG-W5-08: the owner's sharing switch, and the clients of the owner's other salons. */
@RestController
@RequestMapping("/api/clients")
public class SharedClientController {

    private final SharedClientService shared;

    public SharedClientController(SharedClientService shared) {
        this.shared = shared;
    }

    /** Owner-only (TeamPermissions). The switch belongs to the verified caller, never a body id. */
    @GetMapping("/sharing")
    public Map<String, Object> getSharing(@RequestHeader(value = "X-User-Id", required = false) String userId) {
        return Map.of("shareClients", userId != null && userId.matches("\\d+") && shared.isSharing(Long.parseLong(userId)));
    }

    @PutMapping("/sharing")
    public Map<String, Object> setSharing(@RequestHeader(value = "X-User-Id", required = false) String userId,
                                          @RequestBody Map<String, Object> body) {
        if (userId == null || !userId.matches("\\d+")) {
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.UNAUTHORIZED);
        }
        boolean on = Boolean.TRUE.equals(body.get("shareClients"));
        shared.setSharing(Long.parseLong(userId), on);
        return Map.of("shareClients", on);
    }

    /** Clients of the owner's other salons, for the salon named by ?businessId= (tenant-checked). */
    @GetMapping("/shared")
    @IdsOut(value = PublicIdKind.CLIENT, keys = {@IdsOut.Key(name = "salonId", kind = PublicIdKind.BUSINESS)})
    public List<Map<String, Object>> search(@RequestParam @IdOf(PublicIdKind.BUSINESS) long businessId,
                                            @RequestParam(required = false) String q,
                                            @RequestParam(defaultValue = "false") boolean includeOwn) {
        return shared.search(businessId, q, includeOwn);
    }

    /** One client's visits across the owner's salons (owner-only; the client must belong to ?businessId=). */
    @GetMapping("/shared/{clientId}/visits")
    @IdsOut(value = PublicIdKind.APPOINTMENT, keys = {@IdsOut.Key(name = "salonId", kind = PublicIdKind.BUSINESS)})
    public List<Map<String, Object>> visits(@PathVariable @IdOf(PublicIdKind.CLIENT) long clientId,
                                            @RequestParam @IdOf(PublicIdKind.BUSINESS) long businessId) {
        return shared.ownerVisits(businessId, clientId);
    }

    /** Adds a shared client to this salon so it can be booked here. */
    @PostMapping("/shared/{clientId}/adopt")
    @IdsOut(PublicIdKind.CLIENT)
    public ResponseEntity<Map<String, Object>> adopt(@PathVariable @IdOf(PublicIdKind.CLIENT) long clientId,
                                                     @RequestParam @IdOf(PublicIdKind.BUSINESS) long businessId) {
        long localId = shared.adopt(businessId, clientId);
        return ResponseEntity.ok(Map.of("id", localId));
    }
}
