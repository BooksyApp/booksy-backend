package com.booksy.platform.ops;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.platform.ids.api.IdRef;
import com.booksy.platform.ids.api.PublicIdKind;
import com.booksy.platform.ids.api.PublicIds;

/** Salon readiness + release/link health for the back office (FULL admins only). */
@RestController
@RequestMapping("/api/admin")
@PreAuthorize("hasRole('ADMIN')")
public class ReadinessAdminController {

    private final SalonReadinessService readiness;
    private final ReleasesService releases;
    private final PublicIds publicIds;

    public ReadinessAdminController(SalonReadinessService readiness, ReleasesService releases, PublicIds publicIds) {
        this.readiness = readiness;
        this.releases = releases;
        this.publicIds = publicIds;
    }

    /** A salon ref from the admin app: its public UUID (the normal case) or the legacy number. */
    private long internalId(String raw) {
        IdRef ref = IdRef.parse(raw == null ? null : raw.trim());
        if (ref == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Salon id düzgün deyil");
        if (!ref.isUuid()) return ref.numeric();
        try {
            return publicIds.resolveBusiness(ref.uuid());
        } catch (RuntimeException e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Salon tapılmadı");
        }
    }

    /** The response carries the public UUID, like every other admin payload; the internal id never leaves. */
    private List<Map<String, Object>> withPublicIds(List<Map<String, Object>> rows) {
        List<Long> ids = new ArrayList<>();
        for (Map<String, Object> r : rows) ids.add(((Number) r.get("businessId")).longValue());
        Map<Long, UUID> pub = ids.isEmpty() ? Map.of() : publicIds.toPublicAll(PublicIdKind.BUSINESS, ids);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            Map<String, Object> copy = new HashMap<>(r);
            UUID u = pub.get(((Number) r.get("businessId")).longValue());
            if (u != null) copy.put("businessId", u.toString());
            out.add(copy);
        }
        return out;
    }

    @GetMapping("/businesses/{id}/readiness")
    public Map<String, Object> one(@PathVariable("id") String id) {
        return withPublicIds(List.of(readiness.one(internalId(id)))).get(0);
    }

    @GetMapping("/businesses/readiness")
    public List<Map<String, Object>> batch(@RequestParam("ids") String ids) {
        List<Long> parsed = new ArrayList<>();
        for (String p : ids.split(",")) {
            if (p.isBlank()) continue;
            try {
                parsed.add(internalId(p));
            } catch (ResponseStatusException e) {
                if (e.getStatusCode() == HttpStatus.NOT_FOUND) continue; // unknown salons are skipped, like before
                throw e;
            }
        }
        return withPublicIds(readiness.many(parsed));
    }

    @GetMapping("/releases")
    public Map<String, Object> releases() {
        return releases.snapshot();
    }
}
