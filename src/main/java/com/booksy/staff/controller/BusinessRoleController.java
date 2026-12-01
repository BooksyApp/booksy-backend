package com.booksy.staff.controller;

import java.util.List;
import java.util.Map;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.IdsOut;
import com.booksy.platform.ids.api.PublicIdKind;
import com.booksy.staff.service.BusinessRoleService;

/** A salon's roles. Writes are owner-only (TenantAuthorizationFilter / TeamPermissions). */
@RestController
@RequiredArgsConstructor
@IdsOut(value = PublicIdKind.BUSINESS_ROLE, keys = {@IdsOut.Key(name = "memberIds", kind = PublicIdKind.STAFF)})
public class BusinessRoleController {

    private final BusinessRoleService roles;

    /** What a role can allow, grouped for the Roles page. */
    @GetMapping("/api/team-permissions")
    public List<Map<String, Object>> catalog() {
        return roles.catalog();
    }

    /** The catalogue grouped by area, with AZ / RU names. */
    @GetMapping("/api/team-permissions/groups")
    public List<Map<String, Object>> catalogGroups() {
        return roles.catalogGroups();
    }

    /** PERMS-2026-12: the preset roles' granular keys, offered as templates on the Roles screens. */
    @GetMapping("/api/team-permissions/presets")
    public Map<String, Object> presets() {
        return roles.presets();
    }

    @GetMapping("/api/businesses/{businessId}/roles")
    public List<Map<String, Object>> list(@PathVariable long businessId) {
        return roles.list(businessId);
    }

    @PostMapping("/api/businesses/{businessId}/roles")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Object> create(@PathVariable long businessId, @RequestBody Map<String, Object> body) {
        return roles.create(businessId, body);
    }

    @PutMapping("/api/businesses/{businessId}/roles/{roleId}")
    public Map<String, Object> update(@PathVariable long businessId, @PathVariable @IdOf(PublicIdKind.BUSINESS_ROLE) long roleId,
                                      @RequestBody Map<String, Object> body) {
        return roles.update(businessId, roleId, body);
    }

    @DeleteMapping("/api/businesses/{businessId}/roles/{roleId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable long businessId, @PathVariable @IdOf(PublicIdKind.BUSINESS_ROLE) long roleId) {
        roles.delete(businessId, roleId);
    }
}
