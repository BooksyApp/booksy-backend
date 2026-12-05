package com.booksy.platform.admin;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.IdRef;
import com.booksy.platform.ids.api.PublicIdKind;
import com.booksy.platform.ids.api.PublicIds;

/**
 * Detail-sheet data for the back office: salon timeline / daily bookings / ratings, a person's events, risk
 * silence and blocklist restore. Access follows AdminAccess: reads under /businesses follow the existing salon
 * rules, /people and every POST are FULL admins only. Ids in the payloads are public UUIDs (none are returned).
 */
@RestController
@RequestMapping("/api/admin")
@PreAuthorize("hasRole('ADMIN')")
public class AdminWowController {

    private final AdminWowService wow;
    private final AdminListsService lists;
    private final PlatformRiskService risk;
    private final PlatformTrustService trust;
    private final PublicIds publicIds;

    public AdminWowController(AdminWowService wow, AdminListsService lists, PlatformRiskService risk,
                              PlatformTrustService trust, PublicIds publicIds) {
        this.wow = wow;
        this.lists = lists;
        this.risk = risk;
        this.trust = trust;
        this.publicIds = publicIds;
    }

    @GetMapping("/businesses/{publicId}/timeline")
    public List<Map<String, Object>> timeline(@PathVariable("publicId") @IdOf(PublicIdKind.BUSINESS) long businessId) {
        return wow.salonTimeline(businessId, String.valueOf(publicIds.toPublic(PublicIdKind.BUSINESS, businessId)));
    }

    @GetMapping("/businesses/{publicId}/bookings/daily")
    public List<Map<String, Object>> daily(@PathVariable("publicId") @IdOf(PublicIdKind.BUSINESS) long businessId,
                                           @RequestParam(defaultValue = "30") int days) {
        return wow.salonBookingsDaily(businessId, days);
    }

    @GetMapping("/businesses/{publicId}/ratings")
    public Map<String, Object> ratings(@PathVariable("publicId") @IdOf(PublicIdKind.BUSINESS) long businessId) {
        return wow.salonRatings(businessId);
    }

    /** userId: the numeric id the people card uses, or the public UUID. */
    @GetMapping("/people/{userId}/events")
    public List<Map<String, Object>> personEvents(@PathVariable("userId") String userId,
                                                  @RequestParam(defaultValue = "30") int days) {
        return wow.personEvents(userId(userId), days);
    }

    private long userId(String raw) {
        IdRef ref = IdRef.parse(raw == null ? null : raw.trim());
        if (ref == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "İstifadəçi id düzgün deyil");
        if (!ref.isUuid()) return ref.numeric();
        return publicIds.find(PublicIdKind.USER, ref.uuid())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "İstifadəçi tapılmadı"));
    }

    /** {signal, subjectKey, reason, days?=30}: keeps the subject out of the risk lists for that many days. */
    @PostMapping("/risk/silence")
    public Map<String, Object> silence(Authentication auth, @RequestBody Map<String, Object> body) {
        String signal = str(body.get("signal"));
        String key = str(body.get("subjectKey"));
        int days = 30;
        Object d = body.get("days");
        if (d != null) {
            try {
                days = d instanceof Number n ? n.intValue() : Integer.parseInt(String.valueOf(d).trim());
            } catch (NumberFormatException e) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "days rəqəm olmalıdır");
            }
        }
        key = internalKey(signal, key);
        String until = risk.silence(actor(auth), signal, key, str(body.get("reason")), days);
        lists.audit(actor(auth), "risk.silence", "risk", signal + ":" + key, days + " gün: " + str(body.get("reason")));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("until", until);
        out.put("message", "Siqnal " + days + " günlük bağlandı");
        return out;
    }

    /** The risk lists show business ids as public UUIDs; the signal queries key on the internal id. */
    private String internalKey(String signal, String key) {
        if (key == null || !IdRef.isCanonicalUuid(key.trim())) return key;
        UUID u = UUID.fromString(key.trim().toLowerCase());
        PublicIdKind kind = "refundHeavy".equals(signal) ? PublicIdKind.BUSINESS
                : "reviewsWithoutVisits".equals(signal) ? PublicIdKind.REVIEW : null;
        if (kind == null) return key;
        return publicIds.find(kind, u).map(String::valueOf).orElse(key);
    }

    /** Undo of DELETE /blocklist/{id}: the entry is switched back on. */
    @PostMapping("/blocklist/{id}/restore")
    public Map<String, Object> restore(Authentication auth, @PathVariable("id") @IdOf(PublicIdKind.BLOCKLIST_ENTRY) long id) {
        trust.restore(actor(auth), id);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("message", "Blok bərpa olundu");
        return out;
    }

    private static String str(Object o) {
        return o == null ? null : String.valueOf(o);
    }

    private static String actor(Authentication auth) {
        return auth == null || auth.getName() == null ? "unknown" : auth.getName();
    }
}
