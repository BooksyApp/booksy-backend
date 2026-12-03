package com.booksy.staff.controller;

import java.util.List;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.IdRefs;
import com.booksy.platform.ids.api.IdsOut;
import com.booksy.platform.ids.api.PublicIdKind;
import com.booksy.staff.dto.StaffCreateRequest;
import com.booksy.staff.dto.StaffDto;
import com.booksy.staff.service.StaffService;

@RestController
@RequestMapping("/api/staff")
@RequiredArgsConstructor
@Slf4j
@IdsOut(PublicIdKind.STAFF)
public class StaffController {

    private final StaffService staffService;
    private final com.booksy.staff.service.BusinessRoleService roles;
    private final com.booksy.platform.ids.api.PublicIds publicIds;

    /**
     * GET /api/staff/{staffId}
     * Used by booking-service StaffClient to fetch a single staff member with working hours.
     */
    @GetMapping("/{staffId}")
    public ResponseEntity<StaffDto> getStaffById(@PathVariable @IdOf(PublicIdKind.STAFF) Long staffId) {
        log.debug("GET /api/staff/{}", staffId);
        return ResponseEntity.ok(staffService.withInviteStatus(staffService.getById(staffId)));
    }

    /**
     * GET /api/staff
     * Returns active staff. Optional ?businessId= filter.
     * Used by booking-service StaffClient#getAllStaff() (internal, no identity header).
     *
     * An authenticated end-user must scope to a business: the gateway injects
     * X-User-Id and the tenant filter has already verified they own ?businessId=.
     * Without a businessId we cannot scope the result, so returning every tenant's
     * staff would be a cross-tenant leak — reject it. Only internal service-to-service
     * calls (no identity header) or platform ADMINs may list all staff unscoped.
     */
    @GetMapping
    public ResponseEntity<List<StaffDto>> getAllStaff(
            @RequestParam(required = false) Long businessId,
            @RequestHeader(value = "X-User-Id", required = false) String userId,
            @RequestHeader(value = "X-User-Role", required = false) String role) {
        log.debug("GET /api/staff businessId={}", businessId);
        boolean authenticatedEndUser = userId != null && !userId.isBlank()
                && !"ADMIN".equalsIgnoreCase(role);
        if (businessId == null && authenticatedEndUser) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "businessId is required");
        }
        return ResponseEntity.ok(staffService.withInviteStatus(staffService.getAllActive(businessId)));
    }

    /**
     * GET /api/staff/business/{businessId}
     * Returns all active staff for a specific business.
     */
    @GetMapping("/business/{businessId}")
    public ResponseEntity<List<StaffDto>> getStaffByBusiness(@PathVariable Long businessId) {
        log.debug("GET /api/staff/business/{}", businessId);
        return ResponseEntity.ok(staffService.withInviteStatus(staffService.getAllByBusiness(businessId)));
    }

    /**
     * GET /api/staff/{id}/business/{businessId} — dashboard pattern.
     * Verifies the staff's stored businessId matches the path businessId.
     */
    @GetMapping("/{id}/business/{businessId}")
    public ResponseEntity<StaffDto> getStaffByIdAndBusiness(@PathVariable @IdOf(PublicIdKind.STAFF) Long id,
                                                              @PathVariable Long businessId) {
        Long storedBusinessId = staffService.getBusinessIdForStaff(id);
        if (storedBusinessId != null && !storedBusinessId.equals(businessId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "Staff member does not belong to business " + businessId);
        }
        return ResponseEntity.ok(staffService.withInviteStatus(staffService.getById(id)));
    }

    /** GET /api/staff/{staffId}/working-hours — returns working hours for a staff member */
    @GetMapping("/{staffId}/working-hours")
    public ResponseEntity<?> getWorkingHours(@PathVariable @IdOf(PublicIdKind.STAFF) Long staffId) {
        StaffDto staff = staffService.getById(staffId);
        return ResponseEntity.ok(staff.workingHoursStart() != null
                ? java.util.Map.of("workingHoursStart", staff.workingHoursStart(),
                                   "workingHoursEnd", staff.workingHoursEnd())
                : java.util.Map.of());
    }

    /** POST /api/staff — create staff (businessId in request body) */
    @PostMapping
    public ResponseEntity<StaffDto> createStaff(@jakarta.validation.Valid @RequestBody StaffCreateRequest request,
            @RequestHeader(value = "X-User-Id", required = false) String userId) {
        log.info("POST /api/staff name='{}'", request.name());
        return ResponseEntity.status(HttpStatus.CREATED).body(staffService.create(request, parseUserId(userId)));
    }

    /** POST /api/staff/business/{businessId} — dashboard pattern (businessId from path) */
    @PostMapping("/business/{businessId}")
    public ResponseEntity<StaffDto> createStaffForBusiness(@PathVariable Long businessId,
                                                             @jakarta.validation.Valid @RequestBody StaffCreateRequest request,
                                                             @RequestHeader(value = "X-User-Id", required = false) String userId) {
        log.info("POST /api/staff/business/{} name='{}'", businessId, request.name());
        // Inject businessId from path if not provided in body
        // #55: every field must be carried over here. Rebuilding the record by hand is
        // exactly how inviteAndCreateAccount would get silently dropped again.
        StaffCreateRequest withBiz = request.businessId() != null ? request
                : new StaffCreateRequest(businessId, request.name(), request.email(),
                        request.phone(), request.position(), request.avatarUrl(), request.schedule(),
                        request.inviteAndCreateAccount(), request.isActive(), request.platform(), request.visible());
        return ResponseEntity.status(HttpStatus.CREATED).body(staffService.create(withBiz, parseUserId(userId)));
    }

    private static Long parseUserId(String userId) {
        if (userId == null || userId.isBlank()) return null;
        try {
            return Long.valueOf(userId.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * PUT /api/staff/{id} — update staff.
     * If businessId is provided in the request body, verify it matches what is stored
     * to prevent cross-business mutation.
     */
    /**
     * PUT /api/staff/{id}/role — assign a role tier (#293). Ownership is enforced by
     * TenantAuthorizationFilter (the caller must own this staff's business); finer
     * MANAGER/STAFF gating waits on staff login.
     */
    @PutMapping("/{id}/role")
    public ResponseEntity<java.util.Map<String, Object>> setRole(@PathVariable @IdOf(PublicIdKind.STAFF) Long id,
                                                                 @RequestBody java.util.Map<String, Object> body) {
        log.info("PUT /api/staff/{}/role", id);
        // One of the salon's roles by id; an old tier name (OWNER / MANAGER / STAFF) still works.
        Object roleId = body.get("roleId");
        long rid = roleId != null ? IdRefs.toId(publicIds, PublicIdKind.BUSINESS_ROLE, roleId)
                : roles.roleIdForTier(id, body.get("role") == null ? null : String.valueOf(body.get("role")));
        return ResponseEntity.ok(roles.assign(id, rid));
    }

    /** PATCH /api/staff/{id}/visibility {visible} — show/hide a member as a specialist (staff.edit). */
    @PatchMapping("/{id}/visibility")
    public ResponseEntity<StaffDto> setVisibility(@PathVariable @IdOf(PublicIdKind.STAFF) Long id,
                                                  @RequestBody java.util.Map<String, Object> body) {
        Object v = body == null ? null : body.get("visible");
        if (!(v instanceof Boolean visible)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "visible (boolean) is required");
        }
        log.info("PATCH /api/staff/{}/visibility visible={}", id, visible);
        return ResponseEntity.ok(staffService.withInviteStatus(staffService.setVisibility(id, visible)));
    }

    @PutMapping("/{id}")
    public ResponseEntity<StaffDto> updateStaff(@PathVariable @IdOf(PublicIdKind.STAFF) Long id,
                                                 @jakarta.validation.Valid @RequestBody StaffCreateRequest request) {
        log.info("PUT /api/staff/{}", id);
        if (request.businessId() != null) {
            Long storedBusinessId = staffService.getBusinessIdForStaff(id);
            if (storedBusinessId != null && !storedBusinessId.equals(request.businessId())) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                        "Staff member does not belong to the specified business");
            }
        }
        return ResponseEntity.ok(staffService.update(id, request));
    }

    /**
     * PUT /api/staff/{id}/business/{businessId} — dashboard pattern.
     * Verifies the staff's stored businessId matches the path businessId before updating.
     */
    @PutMapping("/{id}/business/{businessId}")
    public ResponseEntity<StaffDto> updateStaffForBusiness(@PathVariable @IdOf(PublicIdKind.STAFF) Long id,
                                                             @PathVariable Long businessId,
                                                             @jakarta.validation.Valid @RequestBody StaffCreateRequest request) {
        log.info("PUT /api/staff/{}/business/{}", id, businessId);
        Long storedBusinessId = staffService.getBusinessIdForStaff(id);
        if (storedBusinessId != null && !storedBusinessId.equals(businessId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "Staff member does not belong to business " + businessId);
        }
        return ResponseEntity.ok(staffService.update(id, request));
    }

    /**
     * DELETE /api/staff/{id} — soft-delete.
     * No businessId in path; the operation is allowed but businessId is not verified here
     * (caller must be authenticated at the gateway level).
     */
    @DeleteMapping("/{id}")
    public ResponseEntity<Void> deactivateStaff(@PathVariable @IdOf(PublicIdKind.STAFF) Long id) {
        log.info("DELETE /api/staff/{}", id);
        staffService.deactivate(id);
        return ResponseEntity.noContent().build();
    }

    /**
     * DELETE /api/staff/{id}/business/{businessId} — dashboard pattern.
     * Verifies the staff's stored businessId matches the path businessId before deleting.
     */
    @DeleteMapping("/{id}/business/{businessId}")
    public ResponseEntity<Void> deactivateStaffForBusiness(@PathVariable @IdOf(PublicIdKind.STAFF) Long id,
                                                             @PathVariable Long businessId) {
        log.info("DELETE /api/staff/{}/business/{}", id, businessId);
        Long storedBusinessId = staffService.getBusinessIdForStaff(id);
        if (storedBusinessId != null && !storedBusinessId.equals(businessId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "Staff member does not belong to business " + businessId);
        }
        staffService.deactivate(id);
        return ResponseEntity.noContent().build();
    }
}
