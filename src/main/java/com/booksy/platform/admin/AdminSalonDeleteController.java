package com.booksy.platform.admin;

import java.util.Map;

import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.IdsOut;
import com.booksy.platform.ids.api.PublicIdKind;

/**
 * Delete a whole, already switched-off salon. FULL admins only: every write (and, via AdminAccess, the preview) is
 * closed to OPERATOR and SUPPORT. The rules live in {@link AdminSalonDeleteService}.
 */
@RestController
@RequestMapping("/api/admin")
@RequiredArgsConstructor
@PreAuthorize("hasRole('ADMIN')")
public class AdminSalonDeleteController {

    private final AdminSalonDeleteService service;

    /** What a delete would remove and what blocks it. */
    @IdsOut(PublicIdKind.BUSINESS)
    @GetMapping("/businesses/{id}/delete-preview")
    public Map<String, Object> preview(@PathVariable @IdOf(PublicIdKind.BUSINESS) long id) {
        return service.preview(id);
    }

    /** The salon's exact name must come as {@code confirmName}, in the body or as a query parameter. */
    @DeleteMapping("/businesses/{id}")
    public Map<String, Object> delete(Authentication auth, @PathVariable @IdOf(PublicIdKind.BUSINESS) long id,
                                      @RequestBody(required = false) Map<String, Object> body,
                                      @RequestParam(name = "confirmName", required = false) String confirmParam) {
        Object fromBody = body == null ? null : body.get("confirmName");
        String confirm = fromBody != null ? String.valueOf(fromBody) : confirmParam;
        String actor = auth == null || auth.getName() == null ? "unknown" : auth.getName();
        return service.delete(actor, id, confirm);
    }
}
