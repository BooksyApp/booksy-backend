package com.booksy.staff.controller;

import java.util.Map;

import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.IdsOut;
import com.booksy.platform.ids.api.PublicIdKind;
import com.booksy.staff.service.StaffInviteService;

@RestController
@RequiredArgsConstructor
@IdsOut(value = PublicIdKind.STAFF_INVITE, keys = {@IdsOut.Key(name = "staffId", kind = PublicIdKind.STAFF)})
public class StaffInviteController {

    private final StaffInviteService invites;

    /** Owner/manager: (re)send the invitation. Tenant-checked through the /api/staff mapping. */
    @PostMapping("/api/staff/{id}/invite")
    public Map<String, Object> invite(@PathVariable @IdOf(PublicIdKind.STAFF) Long id,
            @RequestBody(required = false) Map<String, String> body) {
        return invites.invite(id, body == null ? null : body.get("platform"));
    }

    @GetMapping("/api/public/staff-invites/{token}")
    public Map<String, Object> preview(@PathVariable String token) {
        return invites.preview(token);
    }

    @PostMapping("/api/public/staff-invites/{token}/accept")
    public Map<String, Object> accept(@PathVariable String token, @RequestBody Map<String, String> body) {
        return invites.accept(token, body.get("firstName"), body.get("lastName"), body.get("password"));
    }
}
