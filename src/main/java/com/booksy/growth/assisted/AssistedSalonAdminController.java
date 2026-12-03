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
