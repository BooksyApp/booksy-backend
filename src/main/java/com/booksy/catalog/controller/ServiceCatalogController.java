package com.booksy.catalog.controller;

import java.util.List;
import java.util.Map;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import com.booksy.catalog.dto.*;
import com.booksy.catalog.service.ServiceCatalogService;
import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.IdRefs;
import com.booksy.platform.ids.api.IdsOut;
import com.booksy.platform.ids.api.PublicIdKind;

// Service catalog REST endpoints (services, categories, addons, quick-sale).
@RestController
@RequiredArgsConstructor
@IdsOut(PublicIdKind.SERVICE)
public class ServiceCatalogController {

    private final ServiceCatalogService catalogService;
    private final com.booksy.catalog.service.ServiceDiscountService discounts;
    private final com.booksy.platform.ids.api.PublicIds publicIds;

    // ----- offers -----

    /** Every service the salon sells, with whatever offer is on it. */
    @GetMapping("/api/services/business/{businessId}/discounts")
    public List<Map<String, Object>> discounts(@PathVariable Long businessId) {
        return discounts.forBusiness(businessId);
    }

    /** Set the offer on one service, or clear it by sending no percent. */
    @PutMapping("/api/services/{serviceId}/discount")
    public ResponseEntity<Void> setDiscount(@PathVariable @IdOf(PublicIdKind.SERVICE) Long serviceId,
                                            @RequestBody Map<String, Object> body) {
        discounts.set(businessIdOf(body), serviceId, doubleOrNull(body.get("percent")),
                str(body.get("startsOn")), str(body.get("endsOn")), str(body.get("label")));
        return ResponseEntity.noContent().build();
    }

    /** The same offer across the whole menu — how a salon actually runs a sale. */
    @PutMapping("/api/services/business/{businessId}/discount")
    public Map<String, Object> setAllDiscounts(@PathVariable Long businessId,
                                               @RequestBody Map<String, Object> body) {
        int changed = discounts.setAll(businessId, doubleOrNull(body.get("percent")),
                str(body.get("startsOn")), str(body.get("endsOn")), str(body.get("label")));
        return Map.of("services", changed);
    }

    private long businessIdOf(Map<String, Object> body) {
        Object value = body.get("businessId");
        if (value == null) {
            throw new org.springframework.web.server.ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "businessId is required");
        }
        return IdRefs.toId(publicIds, PublicIdKind.BUSINESS, value);
    }

    private static Double doubleOrNull(Object value) {
        if (value == null || String.valueOf(value).isBlank()) return null;
        return Double.valueOf(String.valueOf(value));
    }

    private static String str(Object value) {
        if (value == null) return null;
        String text = String.valueOf(value).trim();
        return text.isEmpty() ? null : text;
    }

    @GetMapping("/api/services/{serviceId}")
    public ServiceDto getService(@PathVariable @IdOf(PublicIdKind.SERVICE) Long serviceId) {
        return catalogService.getServiceById(serviceId);
    }

    @GetMapping("/api/services/{serviceId}/staff")
    @IdsOut(PublicIdKind.STAFF)
    public List<StaffRefDto> getStaffForService(@PathVariable @IdOf(PublicIdKind.SERVICE) Long serviceId) {
        return catalogService.getStaffForService(serviceId);
    }

    @GetMapping("/api/services/business/{businessId}")
    public List<ServiceDto> getServicesByBusiness(@PathVariable Long businessId) {
        return catalogService.getServicesByBusiness(businessId);
    }

    @GetMapping("/api/services/business/{businessId}/archived")
    public List<ServiceDto> getArchivedServices(@PathVariable Long businessId) {
        return catalogService.getArchivedServices(businessId);
    }

    @PutMapping("/api/services/{id}/business/{businessId}/restore")
    public ServiceDto restoreService(@PathVariable @IdOf(PublicIdKind.SERVICE) Long id, @PathVariable Long businessId) {
        return catalogService.restoreService(id, businessId);
    }

    @GetMapping("/api/services/{id}/business/{businessId}/can-delete")
    public Map<String, Boolean> canDelete(@PathVariable @IdOf(PublicIdKind.SERVICE) Long id, @PathVariable Long businessId) {
        return Map.of("canDelete", catalogService.canDeletePermanently(id, businessId));
    }

    @DeleteMapping("/api/services/{id}/business/{businessId}/permanent")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteServicePermanently(@PathVariable @IdOf(PublicIdKind.SERVICE) Long id, @PathVariable Long businessId) {
        catalogService.deleteServicePermanently(id, businessId);
    }

    /** GET /api/public/studios/{studioId}/services — customer app public endpoint */
    @GetMapping("/api/public/studios/{studioId}/services")
    public List<ServiceDto> getPublicServicesForStudio(@PathVariable @IdOf(PublicIdKind.BUSINESS) Long studioId) {
        return catalogService.getPublicServicesByBusiness(studioId);
    }

    /** GET /api/public/studios/{studioId}/addons — the extras a customer can add to a booking */
    @GetMapping("/api/public/studios/{studioId}/addons")
    @IdsOut(PublicIdKind.ADDON)
    public List<AddonDto> getPublicAddonsForStudio(@PathVariable @IdOf(PublicIdKind.BUSINESS) Long studioId) {
        return catalogService.getAddonsByBusiness(studioId).stream()
                .filter(a -> !Boolean.FALSE.equals(a.isVisible())).toList();
    }

    /** GET /api/public/salons/{salonId}/services — customer app fallback path */
    @GetMapping("/api/public/salons/{salonId}/services")
    public List<ServiceDto> getPublicServicesForSalon(@PathVariable @IdOf(PublicIdKind.BUSINESS) Long salonId) {
        return catalogService.getPublicServicesByBusiness(salonId);
    }

    @PostMapping("/api/services")
    @ResponseStatus(HttpStatus.CREATED)
    public ServiceDto createService(@jakarta.validation.Valid @RequestBody ServiceCreateRequest request) {
        return catalogService.createService(request);
    }

    /** POST /api/services/business/{businessId} — dashboard pattern (businessId from path) */
    @PostMapping("/api/services/business/{businessId}")
    @ResponseStatus(HttpStatus.CREATED)
    public ServiceDto createServiceForBusiness(@PathVariable Long businessId,
                                                @jakarta.validation.Valid @RequestBody ServiceCreateRequest request) {
        ServiceCreateRequest withBiz = request.businessId() != null ? request
                : new ServiceCreateRequest(businessId, request.categoryId(), request.name(),
                        request.description(), request.durationMinutes(), request.price(), request.serviceType(),
                        request.color(), request.imageUrl(), request.priceType(), request.staffIds(),
                        request.isVisible(), request.mobileService(), request.virtualAppointment(),
                        request.bookingInterval(), request.paddingBefore(), request.paddingAfter(),
                        request.processingDuring(), request.processingAfter(),
                        request.availableFrom(), request.availableTo(), request.resourceTypeId(),
                        request.isClass(), request.maxParticipants(),
                        request.questions(), request.messageToClient(), request.parallelClients(), request.taxRate(), request.staffOverrides(),
                        request.travelFee(), request.serviceArea(), request.depositPercent(), request.priceMax());
        return catalogService.createService(withBiz);
    }

    @PutMapping("/api/services/{id}")
    public ServiceDto updateService(@PathVariable @IdOf(PublicIdKind.SERVICE) Long id, @jakarta.validation.Valid @RequestBody ServiceCreateRequest request) {
        return catalogService.updateService(id, request);
    }

    /** PUT /api/services/{id}/business/{businessId} — dashboard pattern */
    @PutMapping("/api/services/{id}/business/{businessId}")
    public ServiceDto updateServiceForBusiness(@PathVariable @IdOf(PublicIdKind.SERVICE) Long id,
                                                @PathVariable Long businessId,
                                                @jakarta.validation.Valid @RequestBody ServiceCreateRequest request) {
        // Merge path businessId into request so the service layer can validate ownership
        ServiceCreateRequest withBiz = new ServiceCreateRequest(
                businessId, request.categoryId(), request.name(),
                request.description(), request.durationMinutes(), request.price(), request.serviceType(),
                request.color(), request.imageUrl(), request.priceType(), request.staffIds(),
                request.isVisible(), request.mobileService(), request.virtualAppointment(),
                request.bookingInterval(), request.paddingBefore(), request.paddingAfter(),
                request.processingDuring(), request.processingAfter(),
                        request.availableFrom(), request.availableTo(), request.resourceTypeId(),
                        request.isClass(), request.maxParticipants(),
                        request.questions(), request.messageToClient(), request.parallelClients(), request.taxRate(), request.staffOverrides(),
                        request.travelFee(), request.serviceArea(), request.depositPercent(), request.priceMax());
        return catalogService.updateService(id, withBiz);
    }

    @DeleteMapping("/api/services/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteService(@PathVariable @IdOf(PublicIdKind.SERVICE) Long id) {
        catalogService.deactivateService(id);
    }

    /** DELETE /api/services/{id}/business/{businessId} — dashboard pattern */
    @DeleteMapping("/api/services/{id}/business/{businessId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteServiceForBusiness(@PathVariable @IdOf(PublicIdKind.SERVICE) Long id, @PathVariable Long businessId) {
        catalogService.deactivateServiceForBusiness(id, businessId);
    }

    @PostMapping("/api/services/{serviceId}/staff/{staffId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)   // #135: idempotent link, no body to return
    public void assignStaff(@PathVariable @IdOf(PublicIdKind.SERVICE) Long serviceId, @PathVariable @IdOf(PublicIdKind.STAFF) Long staffId) {
        catalogService.assignStaffToService(serviceId, staffId);
    }

    @DeleteMapping("/api/services/{serviceId}/staff/{staffId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void removeStaff(@PathVariable @IdOf(PublicIdKind.SERVICE) Long serviceId, @PathVariable @IdOf(PublicIdKind.STAFF) Long staffId) {
        catalogService.removeStaffFromService(serviceId, staffId);
    }

    /**
     * GET /api/services/assignments/business/{businessId}/staff/{staffId}
     * The service IDs a staff member can perform (used by the dashboard staff form).
     * businessId in the path lets the tenant filter enforce ownership.
     */
    @GetMapping("/api/services/assignments/business/{businessId}/staff/{staffId}")
    @IdsOut(PublicIdKind.SERVICE)
    public List<Long> getServicesForStaff(@PathVariable Long businessId, @PathVariable @IdOf(PublicIdKind.STAFF) Long staffId) {
        return catalogService.getServiceIdsForStaff(businessId, staffId);
    }

    /**
     * PUT /api/services/assignments/business/{businessId}/staff/{staffId}
     * Replace the set of services this staff member can perform. Returns the new set.
     */
    @PutMapping("/api/services/assignments/business/{businessId}/staff/{staffId}")
    @IdsOut(PublicIdKind.SERVICE)
    public List<Long> setServicesForStaff(@PathVariable Long businessId, @PathVariable @IdOf(PublicIdKind.STAFF) Long staffId,
                                          @RequestBody StaffServicesRequest request) {
        catalogService.setStaffServices(businessId, staffId, request.serviceIds());
        return catalogService.getServiceIdsForStaff(businessId, staffId);
    }

    @GetMapping("/api/categories/business/{businessId}")
    @IdsOut(PublicIdKind.CATEGORY)
    public List<CategoryDto> getCategories(@PathVariable Long businessId) {
        return catalogService.getCategoriesByBusiness(businessId);
    }

    @PostMapping("/api/categories")
    @ResponseStatus(HttpStatus.CREATED)
    @IdsOut(PublicIdKind.CATEGORY)
    public CategoryDto createCategory(@jakarta.validation.Valid @RequestBody CategoryRequest body) {
        if (body.businessId() == null) {
            throw new org.springframework.web.server.ResponseStatusException(
                HttpStatus.BAD_REQUEST, "businessId is required");
        }
        return catalogService.createCategory(body.businessId(), requireName(body), body.description());
    }

    /** POST /api/categories/business/{businessId} — dashboard pattern */
    @PostMapping("/api/categories/business/{businessId}")
    @ResponseStatus(HttpStatus.CREATED)
    @IdsOut(PublicIdKind.CATEGORY)
    public CategoryDto createCategoryForBusiness(@PathVariable Long businessId,
                                                  @jakarta.validation.Valid @RequestBody CategoryRequest body) {
        return catalogService.createCategory(businessId, requireName(body), body.description());
    }

    private static String requireName(CategoryRequest body) {
        if (body.name() == null || body.name().isBlank()) {
            throw new org.springframework.web.server.ResponseStatusException(HttpStatus.BAD_REQUEST, "name is required");
        }
        return body.name().trim();
    }

    /** PUT /api/categories/{id}/business/{businessId} — dashboard pattern */
    @PutMapping("/api/categories/{id}/business/{businessId}")
    @IdsOut(PublicIdKind.CATEGORY)
    public CategoryDto updateCategory(@PathVariable @IdOf(PublicIdKind.CATEGORY) Long id, @PathVariable Long businessId,
                                       @jakarta.validation.Valid @RequestBody CategoryRequest body) {
        return catalogService.updateCategory(id, businessId, body.name(), body.description());
    }

    /** DELETE /api/categories/{id}/business/{businessId} — dashboard pattern */
    @DeleteMapping("/api/categories/{id}/business/{businessId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteCategory(@PathVariable @IdOf(PublicIdKind.CATEGORY) Long id, @PathVariable Long businessId) {
        catalogService.deleteCategory(id, businessId);
    }

    // ── Services by category ──────────────────────────────────────────────────

    /** GET /api/services/category/{categoryId} */
    @GetMapping("/api/services/category/{categoryId}")
    public List<ServiceDto> getServicesByCategory(@PathVariable @IdOf(PublicIdKind.CATEGORY) Long categoryId) {
        return catalogService.getServicesByCategory(categoryId);
    }

    /** GET /api/services/{serviceId}/combo-items */
    @GetMapping("/api/services/{serviceId}/combo-items")
    public List<Map<String, Object>> getComboItems(@PathVariable @IdOf(PublicIdKind.SERVICE) Long serviceId) {
        return catalogService.getComboItems(serviceId);
    }

    // ── Addons ────────────────────────────────────────────────────────────────

    /** GET /api/addons/business/{businessId} */
    @GetMapping("/api/addons/business/{businessId}")
    @IdsOut(PublicIdKind.ADDON)
    public List<AddonDto> getAddonsByBusiness(@PathVariable Long businessId) {
        return catalogService.getAddonsByBusiness(businessId);
    }

    /** POST /api/addons/business/{businessId} */
    @PostMapping("/api/addons/business/{businessId}")
    @ResponseStatus(HttpStatus.CREATED)
    @IdsOut(PublicIdKind.ADDON)
    public AddonDto createAddon(@PathVariable Long businessId,
                               @jakarta.validation.Valid @RequestBody AddonRequest body) {
        return catalogService.createAddon(businessId, body);
    }

    /** PUT /api/addons/{id}/business/{businessId} */
    @PutMapping("/api/addons/{id}/business/{businessId}")
    @IdsOut(PublicIdKind.ADDON)
    public AddonDto updateAddon(@PathVariable @IdOf(PublicIdKind.ADDON) Long id, @PathVariable Long businessId,
                               @jakarta.validation.Valid @RequestBody AddonRequest body) {
        return catalogService.updateAddon(id, businessId, body);
    }

    /** DELETE /api/addons/{id}/business/{businessId} */
    @DeleteMapping("/api/addons/{id}/business/{businessId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteAddon(@PathVariable @IdOf(PublicIdKind.ADDON) Long id, @PathVariable Long businessId) {
        catalogService.deleteAddon(id, businessId);
    }

    // ── Quick Sale ────────────────────────────────────────────────────────────

    /** GET /api/quick-sale/business/{businessId} */
    @GetMapping("/api/quick-sale/business/{businessId}")
    @IdsOut(PublicIdKind.QUICK_SALE_ITEM)
    public List<QuickSaleItemDto> getQuickSaleItems(@PathVariable Long businessId) {
        return catalogService.getQuickSaleItems(businessId);
    }

    /** PUT /api/quick-sale/business/{businessId} — body: array of service IDs */
    @PutMapping("/api/quick-sale/business/{businessId}")
    @IdsOut(PublicIdKind.QUICK_SALE_ITEM)
    public List<QuickSaleItemDto> updateQuickSaleItems(@PathVariable Long businessId,
                                                        @RequestBody List<Object> serviceIds) {
        List<Long> ids = serviceIds == null ? List.of()
                : serviceIds.stream().map(v -> IdRefs.toId(publicIds, PublicIdKind.SERVICE, v)).toList();
        return catalogService.updateQuickSaleItems(businessId, ids);
    }
}
