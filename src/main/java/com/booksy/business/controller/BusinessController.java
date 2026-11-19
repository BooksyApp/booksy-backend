package com.booksy.business.controller;

import java.util.List;
import java.util.Map;

import jakarta.validation.Valid;

import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import com.booksy.business.dto.BranchCreateRequest;
import com.booksy.business.dto.BusinessCreateRequest;
import com.booksy.business.dto.BusinessSettingsDto;
import com.booksy.business.dto.BusinessSettingsUpdateRequest;
import com.booksy.business.dto.BusinessUpdateRequest;
import com.booksy.business.service.BusinessService;
import com.booksy.business.service.BusinessSettingsService;
import com.booksy.business.service.PanelSalonResolver;
import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.IdsOut;
import com.booksy.platform.ids.api.PublicIdKind;

@Slf4j
@RestController
@RequestMapping("/api/businesses")
@IdsOut(value = PublicIdKind.BUSINESS, keys = {@IdsOut.Key(name = "myStaffId", kind = PublicIdKind.STAFF), @IdsOut.Key(name = "parentBusinessId", kind = PublicIdKind.BUSINESS)})
public class BusinessController {

    private final BusinessService businessService;
    private final BusinessSettingsService settingsService;
    private final PanelSalonResolver panelSalons;

    public BusinessController(BusinessService businessService, BusinessSettingsService settingsService,
            PanelSalonResolver panelSalons) {
        this.businessService = businessService;
        this.settingsService = settingsService;
        this.panelSalons = panelSalons;
    }

    /**
     * GET /api/businesses/panel/{key} — the salon behind a panel URL segment
     * ({@code <slug>_<publicId>}) for its owner or team only; 404 for anyone else (never 403,
     * so a guessed key does not confirm a salon exists). {@code canonical=false} means the
     * slug is stale and the client should move to {@code panelKey}.
     */
    @GetMapping("/panel/{key}")
    public ResponseEntity<Map<String, Object>> resolvePanel(@PathVariable String key,
            @RequestHeader(value = "X-User-Id", required = false) String callerId) {
        long userId;
        try {
            userId = Long.parseLong(callerId == null ? "" : callerId.trim());
        } catch (NumberFormatException e) {
            return ResponseEntity.notFound().build();
        }
        return panelSalons.resolve(userId, key).map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    /** GET /api/businesses/{id}/settings — branding + booking rules (#292). */
    @GetMapping("/{id}/settings")
    public BusinessSettingsDto getSettings(@PathVariable @IdOf(PublicIdKind.BUSINESS) long id) {
        return settingsService.get(id);
    }

    /** PUT /api/businesses/{id}/settings — partial update (#292). */
    /** FG-W4-13: the salon's Google review link, offered to customers who rate 4 or 5 stars. */
    @PutMapping("/{id}/google-review-link")
    public Map<String, Object> updateGoogleReviewLink(@PathVariable @IdOf(PublicIdKind.BUSINESS) long id,
            @RequestBody Map<String, String> body) {
        return businessService.updateGoogleReviewUrl(id, body.get("url"));
    }

    @PutMapping("/{id}/settings")
    public BusinessSettingsDto updateSettings(@PathVariable @IdOf(PublicIdKind.BUSINESS) long id,
            @Valid @RequestBody BusinessSettingsUpdateRequest body) {
        return settingsService.update(id, body);
    }

    /** GET /api/businesses/{id}/settings/notification-texts — the salon's booking-email paragraphs (FG-W3-11). */
    @GetMapping("/{id}/settings/notification-texts")
    public Map<String, Map<String, String>> getNotificationTexts(@PathVariable @IdOf(PublicIdKind.BUSINESS) long id) {
        return settingsService.notificationTexts(id);
    }

    /** PUT /api/businesses/{id}/settings/notification-texts — replaces all paragraphs (FG-W3-11). */
    @PutMapping("/{id}/settings/notification-texts")
    public Map<String, Map<String, String>> updateNotificationTexts(@PathVariable @IdOf(PublicIdKind.BUSINESS) long id,
            @RequestBody Map<String, Map<String, String>> body) {
        return settingsService.updateNotificationTexts(id, body);
    }

    /** POST /api/businesses — create a new business */
    @PostMapping
    public ResponseEntity<Map<String, Object>> createBusiness(
            @Valid @RequestBody BusinessCreateRequest body,
            @RequestHeader(value = "X-User-Id", required = false) String callerId) {
        Map<String, Object> result = businessService.createBusiness(body, callerId);
        return ResponseEntity.status(HttpStatus.CREATED).body(result);
    }

    /** GET /api/businesses/{id} — get business by ID */
    @GetMapping("/{id}")
    public ResponseEntity<Map<String, Object>> getBusinessById(@PathVariable @IdOf(PublicIdKind.BUSINESS) Long id) {
        Map<String, Object> result = businessService.getBusinessById(id);
        return ResponseEntity.ok(result);
    }

    /** GET /api/businesses/owner/{ownerId} — list businesses for an owner */
    @GetMapping("/owner/{ownerId}")
    public ResponseEntity<List<Map<String, Object>>> getByOwner(@PathVariable @IdOf(PublicIdKind.USER) Long ownerId) {
        List<Map<String, Object>> result = businessService.getBusinessesByOwner(ownerId);
        return ResponseEntity.ok(result);
    }

    /** GET /api/businesses/{id}/readiness — what is still missing before customers can book */
    @GetMapping("/{id}/readiness")
    public ResponseEntity<Map<String, Object>> readiness(@PathVariable @IdOf(PublicIdKind.BUSINESS) Long id) {
        return ResponseEntity.ok(businessService.readiness(id));
    }

    /** PUT /api/businesses/{id} — update business */
    @PutMapping("/{id}")
    public ResponseEntity<Map<String, Object>> updateBusiness(
            @PathVariable @IdOf(PublicIdKind.BUSINESS) Long id, @Valid @RequestBody BusinessUpdateRequest body) {
        Map<String, Object> result = businessService.updateBusiness(id, body);
        return ResponseEntity.ok(result);
    }

    /** POST /api/businesses/{businessId}/branches — create a branch */
    @PostMapping("/{businessId}/branches")
    public ResponseEntity<Map<String, Object>> createBranch(
            @PathVariable Long businessId, @Valid @RequestBody BranchCreateRequest body) {
        Map<String, Object> result = businessService.createBranch(businessId, body);
        return ResponseEntity.status(HttpStatus.CREATED).body(result);
    }

    /** GET /api/businesses/{businessId}/branches — list branches */
    @GetMapping("/{businessId}/branches")
    public ResponseEntity<List<Map<String, Object>>> getBranches(@PathVariable Long businessId) {
        List<Map<String, Object>> result = businessService.getBranches(businessId);
        return ResponseEntity.ok(result);
    }
}
