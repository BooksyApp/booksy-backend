package com.booksy.growth.assisted;

import java.util.List;
import java.util.Map;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.IdsOut;
import com.booksy.platform.ids.api.PublicIdKind;

/**
 * Köməkli qeydiyyat: the team creates a salon for an owner, who claims it by email. FULL admins only
 * (AdminAccess blocks OPERATOR and SUPPORT here, reads included: it lists owners' emails).
 */
@RestController
@RequestMapping("/api/admin/assisted-salons")
@PreAuthorize("hasRole('ADMIN')")
public class AssistedSalonAdminController {

    private final AssistedSalonService service;

    public AssistedSalonAdminController(AssistedSalonService service) {
        this.service = service;
    }

    @IdsOut(value = PublicIdKind.BUSINESS, nested = @IdsOut.Nest(key = "items", kind = PublicIdKind.BUSINESS))
    @GetMapping
    public Map<String, Object> list(@RequestParam(required = false) String status,
                                    @RequestParam(required = false) String q,
                                    @RequestParam(defaultValue = "0") int page,
                                    @RequestParam(defaultValue = "20") int size) {
        return service.list(status, q, page, size);
    }

    @IdsOut(skip = true, value = PublicIdKind.BUSINESS)
    @GetMapping("/packs")
    public List<Map<String, Object>> packs() {
        return service.packs();
    }

    @IdsOut(PublicIdKind.BUSINESS)
    @ResponseStatus(HttpStatus.CREATED)
    @PostMapping
    public Map<String, Object> create(Authentication auth, HttpServletRequest http,
                                      @RequestBody AssistedSalonService.CreateRequest body) {
        return service.create(body, actor(auth), actorId(http));
    }

    /** Several owners at once, one email per line in the admin: each row commits on its own and reports created / exists / invalid. */
    @IdsOut(value = PublicIdKind.BUSINESS, nested = @IdsOut.Nest(key = "results", kind = PublicIdKind.BUSINESS))
    @PostMapping("/bulk")
    public Map<String, Object> bulk(Authentication auth, HttpServletRequest http, @RequestBody BulkRequest body) {
        List<String> emails = body == null || body.emails() == null ? List.of() : body.emails();
        if (emails.isEmpty() || emails.size() > MAX_BULK) {
            throw new org.springframework.web.server.ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Bir dəfəyə 1 ilə " + MAX_BULK + " e-poçt göndərmək olar");
        }
        String actor = actor(auth);
        Long actorId = actorId(http);
        java.util.Set<String> seen = new java.util.HashSet<>();
        List<Map<String, Object>> results = new java.util.ArrayList<>();
        boolean stop = false;
        for (String e : emails) {
            if (stop) {
                results.add(new java.util.LinkedHashMap<>(Map.of("email", e == null ? "" : e.trim(), "status", "limit",
                        "message", "Saatlıq limit dolub, bu e-poçt işlənmədi")));
                continue;
            }
            Map<String, Object> r = service.bulkRow(e, body.defaults(), actor, actorId, seen);
            stop = "limit".equals(r.get("status"));
            results.add(r);
        }
        Map<String, Object> out = new java.util.LinkedHashMap<>();
        out.put("results", results);
        for (String s : List.of("created", "exists", "invalid", "limit", "error")) {
            out.put(s, results.stream().filter(r -> s.equals(r.get("status"))).count());
        }
        return out;
    }

    public record BulkRequest(List<String> emails, AssistedSalonService.CreateRequest defaults) {}

    private static final int MAX_BULK = 50;

    @IdsOut(PublicIdKind.BUSINESS)
    @PostMapping("/{id}/resend")
    public Map<String, Object> resend(Authentication auth, HttpServletRequest http,
                                      @PathVariable @IdOf(PublicIdKind.BUSINESS) long id) {
        return service.resend(id, actor(auth), actorId(http));
    }

    @IdsOut(PublicIdKind.BUSINESS)
    @PostMapping("/{id}/revoke")
    public Map<String, Object> revoke(Authentication auth, HttpServletRequest http,
                                      @PathVariable @IdOf(PublicIdKind.BUSINESS) long id) {
        return service.revoke(id, actor(auth), actorId(http));
    }

    private static String actor(Authentication auth) {
        return auth == null || auth.getName() == null ? "unknown" : auth.getName();
    }

    private static Long actorId(HttpServletRequest http) {
        try {
            String h = http.getHeader("X-User-Id");
            return h == null || h.isBlank() ? null : Long.valueOf(h.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
