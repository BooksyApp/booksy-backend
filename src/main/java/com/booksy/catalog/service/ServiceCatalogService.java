package com.booksy.catalog.service;

import com.booksy.catalog.dto.*;
import com.booksy.catalog.model.*;
import com.booksy.catalog.repository.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

@Service
@RequiredArgsConstructor
@Slf4j
public class ServiceCatalogService {

    private final ServiceRepository serviceRepository;
    private final CategoryRepository categoryRepository;
    private final ServiceStaffAssignmentRepository assignmentRepository;
    private final AddonRepository addonRepository;
    private final QuickSaleItemRepository quickSaleItemRepository;

    @Transactional(readOnly = true)
    public ServiceDto getServiceById(Long id) {
        ServiceEntity s = serviceRepository.findByIdAndIsActiveTrue(id)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Service not found: " + id));
        return toDto(s);
    }

    @Transactional(readOnly = true)
    public List<ServiceDto> getServicesByBusiness(Long businessId) {
        return toDtos(serviceRepository.findByBusinessIdAndIsActiveTrue(businessId));
    }

    /**
     * Customer-facing service list: only services that are active AND visible.
     * Services with "Allow self-booking" off (is_visible=false) are admin-only
     * and must not appear in the customer app. The admin list above is unfiltered.
     */
    @Transactional(readOnly = true)
    public List<ServiceDto> getPublicServicesByBusiness(Long businessId) {
        return toDtos(serviceRepository.findByBusinessIdAndIsActiveTrueAndIsVisibleTrue(businessId));
    }

    @Transactional(readOnly = true)
    public List<StaffRefDto> getStaffForService(Long serviceId) {
        return assignmentRepository.findByServiceId(serviceId)
            .stream()
            .map(a -> new StaffRefDto((int)(long) a.getStaffId(), "Staff " + a.getStaffId(), null, null))
            .toList();
    }

    @Transactional
    public ServiceDto createService(ServiceCreateRequest req) {
        if (req.price() != null && req.price().compareTo(java.math.BigDecimal.ZERO) < 0) {
            throw new org.springframework.web.server.ResponseStatusException(
                org.springframework.http.HttpStatus.BAD_REQUEST, "Price cannot be negative");
        }
        // #201: a category must belong to the same business as the service.
        if (req.categoryId() != null) {
            Long catBiz = categoryRepository.findById(req.categoryId())
                .map(Category::getBusinessId).orElse(null);
            if (catBiz == null || !catBiz.equals(req.businessId())) {
                throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "Category " + req.categoryId() + " does not belong to business " + req.businessId());
            }
        }
        ServiceEntity entity = new ServiceEntity();
        entity.setBusinessId(req.businessId());
        entity.setCategoryId(req.categoryId());
        entity.setName(req.name());
        entity.setDescription(req.description());
        entity.setDuration(req.durationMinutes() != null ? req.durationMinutes() : 60);
        entity.setPrice(req.price() != null ? req.price() : java.math.BigDecimal.ZERO);   // #120: price is NOT NULL
        entity.setServiceType(req.serviceType() != null ? req.serviceType() : "standard");
        entity.setColor(req.color());
        entity.setPriceType(req.priceType() != null ? req.priceType() : "FIXED");
        entity.setIsActive(true);
        entity.setIsVisible(req.isVisible() != null ? req.isVisible() : true);
        entity.setMobileService(req.mobileService() != null ? req.mobileService() : false);
        entity.setVirtualAppointment(req.virtualAppointment() != null ? req.virtualAppointment() : false);
        entity.setBookingInterval(req.bookingInterval() != null ? req.bookingInterval() : 0);
        entity.setPaddingBefore(req.paddingBefore() != null ? req.paddingBefore() : 0);
        entity.setPaddingAfter(req.paddingAfter() != null ? req.paddingAfter() : 0);
        entity.setProcessingDuring(req.processingDuring() != null ? req.processingDuring() : 0);
        entity.setProcessingAfter(req.processingAfter() != null ? req.processingAfter() : 0);
        // #93: createdAt/updatedAt are set by @CreatedDate/@LastModifiedDate (AuditingEntityListener).
        ServiceEntity saved = serviceRepository.save(entity);
        syncStaffAssignments(saved.getId(), req.staffIds());
        return toDto(saved);
    }

    /**
     * Reconcile the service↔staff links to exactly match {@code staffIds}.
     * A null list means "leave assignments untouched" (so callers that don't
     * manage staff don't wipe them); an empty list clears all assignments.
     */
    private void syncStaffAssignments(Long serviceId, java.util.List<Long> staffIds) {
        if (staffIds == null) return;
        java.util.Set<Long> desired = new java.util.HashSet<>(staffIds);
        java.util.Set<Long> current = new java.util.HashSet<>();
        for (ServiceStaffAssignment a : assignmentRepository.findByServiceId(serviceId)) {
            current.add(a.getStaffId());
        }
        for (Long staffId : desired) {
            if (staffId != null && !current.contains(staffId)) assignStaffToService(serviceId, staffId);
        }
        for (Long staffId : current) {
            if (!desired.contains(staffId)) removeStaffFromService(serviceId, staffId);
        }
    }

    @Transactional
    public ServiceDto updateService(Long id, ServiceCreateRequest req) {
        ServiceEntity entity = serviceRepository.findById(id)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Service not found: " + id));
        // Ownership check: if caller supplies a businessId, it must match the stored one
        if (req.businessId() != null && !req.businessId().equals(entity.getBusinessId())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Not your service");
        }
        if (req.name() != null) entity.setName(req.name());
        if (req.description() != null) entity.setDescription(req.description());
        if (req.durationMinutes() != null) entity.setDuration(req.durationMinutes());
        if (req.price() != null && req.price().compareTo(java.math.BigDecimal.ZERO) < 0) {
            throw new org.springframework.web.server.ResponseStatusException(
                org.springframework.http.HttpStatus.BAD_REQUEST, "Price cannot be negative");
        }
        if (req.price() != null) entity.setPrice(req.price());
        if (req.categoryId() != null) entity.setCategoryId(req.categoryId());
        if (req.color() != null) entity.setColor(req.color());
        if (req.priceType() != null) entity.setPriceType(req.priceType());
        if (req.isVisible() != null) entity.setIsVisible(req.isVisible());
        if (req.mobileService() != null) entity.setMobileService(req.mobileService());
        if (req.virtualAppointment() != null) entity.setVirtualAppointment(req.virtualAppointment());
        if (req.bookingInterval() != null) entity.setBookingInterval(req.bookingInterval());
        if (req.paddingBefore() != null) entity.setPaddingBefore(req.paddingBefore());
        if (req.paddingAfter() != null) entity.setPaddingAfter(req.paddingAfter());
        if (req.processingDuring() != null) entity.setProcessingDuring(req.processingDuring());
        if (req.processingAfter() != null) entity.setProcessingAfter(req.processingAfter());
        ServiceEntity saved = serviceRepository.save(entity);   // #93: @LastModifiedDate handles updatedAt
        syncStaffAssignments(saved.getId(), req.staffIds());
        return toDto(saved);
    }

    @Transactional
    public void deactivateService(Long id) {
        ServiceEntity entity = serviceRepository.findById(id)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Service not found: " + id));
        entity.setIsActive(false);
        serviceRepository.save(entity);
    }

    @Transactional
    public void deactivateServiceForBusiness(Long id, Long businessId) {
        ServiceEntity entity = serviceRepository.findById(id)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Service not found: " + id));
        if (!businessId.equals(entity.getBusinessId())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Not your service");
        }
        entity.setIsActive(false);
        serviceRepository.save(entity);
    }

    @Transactional
    public void assignStaffToService(Long serviceId, Long staffId) {
        if (!assignmentRepository.existsByServiceIdAndStaffId(serviceId, staffId)) {
            ServiceStaffAssignment assignment = new ServiceStaffAssignment();
            assignment.setServiceId(serviceId);
            assignment.setStaffId(staffId);
            assignmentRepository.save(assignment);   // #93: @CreatedDate handles createdAt
        }
    }

    @Transactional
    public void removeStaffFromService(Long serviceId, Long staffId) {
        assignmentRepository.deleteByServiceIdAndStaffId(serviceId, staffId);
    }

    /**
     * Service IDs (belonging to {@code businessId}) that {@code staffId} is assigned to.
     * Used by the staff form to show which services a staff member can perform.
     */
    @Transactional(readOnly = true)
    public java.util.List<Long> getServiceIdsForStaff(Long businessId, Long staffId) {
        // #130: one join query instead of loading the whole active catalog to filter in memory.
        return assignmentRepository.findServiceIdsForStaffInBusiness(businessId, staffId);
    }

    /**
     * Reconcile ONE staff member's service links to exactly match {@code serviceIds},
     * restricted to services owned by {@code businessId}. Services outside the business
     * are ignored (never created or deleted), so this can only ever change assignments
     * within the caller's own tenant. A null list leaves assignments untouched.
     */
    @Transactional
    public void setStaffServices(Long businessId, Long staffId, java.util.List<Long> serviceIds) {
        if (serviceIds == null) return;
        // #130: validate the requested ids against the business with a bounded findAllById
        // (request-sized), and read the current links with the join query — no full-catalog load.
        java.util.Set<Long> requested = serviceIds.stream()
            .filter(java.util.Objects::nonNull).collect(java.util.stream.Collectors.toSet());
        java.util.Set<Long> desired = requested.isEmpty() ? java.util.Set.of()
            : serviceRepository.findAllById(requested).stream()
                .filter(s -> businessId.equals(s.getBusinessId()) && Boolean.TRUE.equals(s.getIsActive()))
                .map(ServiceEntity::getId)
                .collect(java.util.stream.Collectors.toSet());
        java.util.Set<Long> current = new java.util.HashSet<>(
            assignmentRepository.findServiceIdsForStaffInBusiness(businessId, staffId));
        for (Long serviceId : desired) {
            if (!current.contains(serviceId)) assignStaffToService(serviceId, staffId);
        }
        for (Long serviceId : current) {
            if (!desired.contains(serviceId)) removeStaffFromService(serviceId, staffId);
        }
    }

    @Transactional(readOnly = true)
    public List<CategoryDto> getCategoriesByBusiness(Long businessId) {
        return categoryRepository.findByBusinessIdAndIsActiveTrue(businessId)   // #182: exclude soft-deleted
            .stream()
            .map(c -> new CategoryDto(c.getId(), c.getBusinessId(), c.getName(), c.getDescription()))
            .toList();
    }

    @Transactional
    public CategoryDto createCategory(Long businessId, String name, String description) {
        Category category = new Category();
        category.setBusinessId(businessId);
        category.setName(name);
        category.setDescription(description);
        Category saved = categoryRepository.save(category);   // #93: @CreatedDate handles createdAt
        return new CategoryDto(saved.getId(), saved.getBusinessId(), saved.getName(), saved.getDescription());
    }

    @Transactional
    public CategoryDto updateCategory(Long id, Long businessId, String name, String description) {
        Category category = categoryRepository.findById(id)
                .orElseThrow(() -> new org.springframework.web.server.ResponseStatusException(
                        org.springframework.http.HttpStatus.NOT_FOUND, "Category not found"));
        // Tenant ownership: the category must belong to the business in the path.
        // The gateway/tenant filter verified the caller owns {businessId}; here we
        // ensure {id} is not another tenant's category (cross-tenant rename/delete).
        if (businessId != null && !businessId.equals(category.getBusinessId())) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.FORBIDDEN,
                    "Category does not belong to business " + businessId);
        }
        if (name != null) category.setName(name);
        if (description != null) category.setDescription(description);
        Category saved = categoryRepository.save(category);
        return new CategoryDto(saved.getId(), saved.getBusinessId(), saved.getName(), saved.getDescription());
    }

    @Transactional
    public void deleteCategory(Long id, Long businessId) {
        Category category = categoryRepository.findById(id)
                .orElseThrow(() -> new org.springframework.web.server.ResponseStatusException(
                        org.springframework.http.HttpStatus.NOT_FOUND, "Category not found"));
        // Tenant ownership: refuse to delete another tenant's category (which would
        // also unlink that tenant's services below).
        if (businessId != null && !businessId.equals(category.getBusinessId())) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.FORBIDDEN,
                    "Category does not belong to business " + businessId);
        }
        // Unlink every service in this category (#208: query by category, do not scan
        // findAll() across all tenants).
        for (ServiceEntity svc : serviceRepository.findByCategoryId(id)) {
            svc.setCategoryId(null);
            serviceRepository.save(svc);
        }
        // #182: soft-delete, matching services/addons — keep the row for audit/restore.
        category.setIsActive(false);
        categoryRepository.save(category);
    }

    // ── Services by category ──────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public List<ServiceDto> getServicesByCategory(Long categoryId) {
        return toDtos(serviceRepository.findByCategoryIdAndIsActiveTrue(categoryId));
    }

    // ── Combo items (stub — returns staff assignments reused as placeholder) ──
    // The services table has no combo relationship yet; return an empty list
    // so the frontend can render without 404.
    @Transactional(readOnly = true)
    public List<Map<String, Object>> getComboItems(Long serviceId) {
        return List.of();
    }

    // ── Addons ────────────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public List<AddonDto> getAddonsByBusiness(Long businessId) {
        return addonRepository.findByBusinessIdAndIsActiveTrue(businessId)
            .stream().map(this::toAddonDto).toList();
    }

    @Transactional
    public AddonDto createAddon(Long businessId, Map<String, Object> body) {
        Addon addon = new Addon();
        addon.setBusinessId(businessId);
        addon.setName((String) body.get("name"));
        addon.setDescription((String) body.getOrDefault("description", null));
        if (body.get("price") != null) {
            BigDecimal price = com.booksy.util.MoneyUtils.toBigDecimal(body.get("price"));
            if (price.signum() < 0) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Addon price cannot be negative");
            }
            addon.setPrice(price);
        }
        if (body.get("priceType") != null) {
            addon.setPriceType(body.get("priceType").toString());
        }
        addon.setColor((String) body.getOrDefault("color", null));
        addon.setIsActive(true);
        addon.setIsVisible(true);
        return toAddonDto(addonRepository.save(addon));
    }

    @Transactional
    public AddonDto updateAddon(Long id, Long businessId, Map<String, Object> body) {
        Addon addon = addonRepository.findById(id)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Addon not found: " + id));
        if (body.containsKey("name") && body.get("name") != null) {
            addon.setName(body.get("name").toString());
        }
        if (body.containsKey("description")) {
            addon.setDescription((String) body.get("description"));
        }
        if (body.containsKey("price") && body.get("price") != null) {
            addon.setPrice(new BigDecimal(body.get("price").toString()));
        }
        if (body.containsKey("priceType") && body.get("priceType") != null) {
            addon.setPriceType(body.get("priceType").toString());
        }
        if (body.containsKey("color")) {
            addon.setColor((String) body.get("color"));
        }
        if (body.containsKey("isActive") && body.get("isActive") != null) {
            addon.setIsActive(Boolean.parseBoolean(body.get("isActive").toString()));
        }
        if (body.containsKey("isVisible") && body.get("isVisible") != null) {
            addon.setIsVisible(Boolean.parseBoolean(body.get("isVisible").toString()));
        }
        return toAddonDto(addonRepository.save(addon));
    }

    @Transactional
    public void deleteAddon(Long id, Long businessId) {
        Addon addon = addonRepository.findById(id)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Addon not found: " + id));
        addon.setIsActive(false);
        addonRepository.save(addon);
    }

    // ── Quick Sale ────────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public List<QuickSaleItemDto> getQuickSaleItems(Long businessId) {
        return quickSaleItemRepository.findByBusinessIdOrderByDisplayOrderAsc(businessId)
            .stream().map(this::toQuickSaleItemDto).toList();
    }

    @Transactional
    public List<QuickSaleItemDto> updateQuickSaleItems(Long businessId, List<Long> serviceIds) {
        // Replace all quick-sale items for this business
        quickSaleItemRepository.deleteByBusinessId(businessId);
        int order = 0;
        for (Long serviceId : serviceIds) {
            ServiceEntity svc = serviceRepository.findById(serviceId).orElse(null);
            if (svc == null || !businessId.equals(svc.getBusinessId())) continue; // #200: same-tenant only
            QuickSaleItem item = new QuickSaleItem();
            item.setBusinessId(businessId);
            item.setServiceId(serviceId);
            item.setServiceName(svc.getName());
            item.setServiceType(svc.getServiceType() != null ? svc.getServiceType().toUpperCase() : "SERVICE");
            item.setDurationMinutes(svc.getDuration());
            item.setPrice(svc.getPrice());
            item.setDisplayOrder(order++);
            quickSaleItemRepository.save(item);
        }
        return quickSaleItemRepository.findByBusinessIdOrderByDisplayOrderAsc(businessId)
            .stream().map(this::toQuickSaleItemDto).toList();
    }

    // ── DTO helpers ───────────────────────────────────────────────────────────

    private AddonDto toAddonDto(Addon a) {
        return new AddonDto(
            a.getId(), a.getBusinessId(), a.getName(), a.getDescription(),
            a.getPrice(), a.getPriceType(), a.getColor(), a.getIsActive(), a.getIsVisible()
        );
    }

    private QuickSaleItemDto toQuickSaleItemDto(QuickSaleItem q) {
        return new QuickSaleItemDto(
            q.getId(), q.getBusinessId(), q.getServiceId(), q.getServiceName(),
            q.getServiceType(), q.getDurationMinutes(), q.getPrice(), q.getPriceType(),
            q.getColor(), q.getDisplayOrder()
        );
    }

    private ServiceDto toDto(ServiceEntity s) {
        String categoryName = s.getCategoryId() != null
            ? categoryRepository.findById(s.getCategoryId()).map(Category::getName).orElse(null)
            : null;
        java.util.List<Long> staffIds = assignmentRepository.findByServiceId(s.getId())
            .stream().map(ServiceStaffAssignment::getStaffId).toList();
        return toDto(s, categoryName, staffIds);
    }

    /**
     * #209: map a whole list of services with a fixed number of queries — one
     * findAllById for the category names, one findByServiceIdIn for the staff links —
     * instead of the 1 + 2N that per-element toDto() would fire.
     */
    private List<ServiceDto> toDtos(List<ServiceEntity> services) {
        if (services.isEmpty()) return List.of();

        java.util.Set<Long> categoryIds = services.stream()
            .map(ServiceEntity::getCategoryId).filter(java.util.Objects::nonNull)
            .collect(java.util.stream.Collectors.toSet());
        java.util.Map<Long, String> categoryNames = categoryIds.isEmpty() ? java.util.Map.of()
            : categoryRepository.findAllById(categoryIds).stream()
                .collect(java.util.stream.Collectors.toMap(Category::getId, Category::getName));

        java.util.List<Long> serviceIds = services.stream().map(ServiceEntity::getId).toList();
        java.util.Map<Long, java.util.List<Long>> staffByService = new java.util.HashMap<>();
        for (ServiceStaffAssignment a : assignmentRepository.findByServiceIdIn(serviceIds)) {
            staffByService.computeIfAbsent(a.getServiceId(), k -> new java.util.ArrayList<>()).add(a.getStaffId());
        }

        return services.stream()
            .map(s -> toDto(s,
                    s.getCategoryId() != null ? categoryNames.get(s.getCategoryId()) : null,
                    staffByService.getOrDefault(s.getId(), List.of())))
            .toList();
    }

    private ServiceDto toDto(ServiceEntity s, String categoryName, java.util.List<Long> staffIds) {
        return new ServiceDto(
            s.getId(), s.getBusinessId(), s.getCategoryId(), categoryName,
            s.getName(), s.getDescription(), s.getDuration(), s.getPrice(), // maps entity.duration → dto.durationMinutes
            s.getServiceType(), s.getIsActive(), s.getIsVisible(),
            s.getColor(), s.getPriceType(), staffIds,
            s.getMobileService(), s.getVirtualAppointment(),
            s.getBookingInterval(), s.getPaddingBefore(), s.getPaddingAfter(),
            s.getProcessingDuring(), s.getProcessingAfter()
        );
    }
}
