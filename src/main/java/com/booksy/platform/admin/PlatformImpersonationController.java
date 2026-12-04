package com.booksy.platform.admin;

import java.util.Map;

import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.PublicIdKind;
import com.booksy.platform.impersonation.ImpersonationService;

/**
 * A-01: admin asks for a one-time code to open an account in the hub. Admin-only (here and
 * in SecurityConfig's /api/admin/** rule); the code is audited before it exists.
 */
@com.booksy.platform.ids.api.IdsOut(com.booksy.platform.ids.api.PublicIdKind.USER)
@RestController
@RequestMapping("/api/admin")
@PreAuthorize("hasRole('ADMIN')")
@RequiredArgsConstructor
public class PlatformImpersonationController {

    private final ImpersonationService impersonation;
    private final com.booksy.platform.ids.api.PublicIds publicIds;

    @PostMapping("/businesses/{id}/impersonation-code")
    public Map<String, Object> forOwner(Authentication auth, @PathVariable @IdOf(PublicIdKind.BUSINESS) long id,
                                        @RequestBody(required = false) Map<String, Object> body) {
        return impersonation.codeForBusinessOwner(actor(auth), id, reason(body));
    }

    @PostMapping("/users/{id}/impersonation-code")
    public Map<String, Object> forUser(Authentication auth, @PathVariable @IdOf(PublicIdKind.USER) long id,
                                       @RequestBody(required = false) Map<String, Object> body) {
        return impersonation.codeForUser(actor(auth), id, businessId(body), reason(body));
    }

    private static String actor(Authentication auth) {
        return auth == null || auth.getName() == null ? "unknown" : auth.getName();
    }

    /** Optional {@code businessId} (numeric or the public salon key) when the account has several salons. */
    private Long businessId(Map<String, Object> body) {
        Object v = body == null ? null : body.get("businessId");
        if (v == null || String.valueOf(v).isBlank()) return null;
        return com.booksy.platform.ids.api.IdRefs.toId(publicIds, PublicIdKind.BUSINESS, v);
    }

    private static String reason(Map<String, Object> body) {
        Object r = body == null ? null : body.get("reason");
        return r == null ? null : String.valueOf(r);
    }
}
