package com.booksy.catalog.service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.catalog.dto.*;
import com.booksy.catalog.model.*;
import com.booksy.catalog.repository.*;

@Service
@RequiredArgsConstructor
@Slf4j
public class ServiceCatalogService {

    private final ServiceRepository serviceRepository;
    private final org.springframework.jdbc.core.JdbcTemplate jdbc;   // #114: offers, unmapped by the entity
    private final CategoryRepository categoryRepository;
    private final ServiceStaffAssignmentRepository assignmentRepository;
    private final AddonRepository addonRepository;
    private final QuickSaleItemRepository quickSaleItemRepository;
    private final com.booksy.staff.api.StaffDirectoryApi staffDirectory;   // #268
    /** Combo steps from salon-hub's combo form; optional so unit tests can build the service without it. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private VisitPackageService visitPackages;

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
        java.time.LocalDate today = java.time.LocalDate.now();
        return withOffers(businessId, toDtos(serviceRepository.findByBusinessIdAndIsActiveTrueAndIsVisibleTrue(businessId).stream()
            // #277: hide a service that is outside its seasonal date window.
            .filter(s -> (s.getAvailableFrom() == null || !today.isBefore(s.getAvailableFrom()))
                      && (s.getAvailableTo() == null || !today.isAfter(s.getAvailableTo())))
            .toList()));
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
        if (req.price() != null && req.price().compareTo(BigDecimal.ZERO) < 0) {
            throw new ResponseStatusException(
                HttpStatus.BAD_REQUEST, "Price cannot be negative");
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
        requireUniqueServiceName(req.businessId(), req.name(), null);   // #275
        ServiceEntity entity = new ServiceEntity();
        entity.setBusinessId(req.businessId());
        entity.setCategoryId(req.categoryId());
        entity.setName(req.name());
        entity.setDescription(req.description());
        entity.setDuration(req.durationMinutes() != null ? req.durationMinutes() : 60);
        entity.setPrice(req.price() != null ? req.price() : BigDecimal.ZERO);   // #120: price is NOT NULL
        entity.setServiceType(req.serviceType() != null ? req.serviceType() : "standard");
        entity.setColor(req.color());
        entity.setImageUrl(com.booksy.platform.storage.ImageStorage.requireUploadUrl(req.imageUrl()));   // #179, SEC-25
        entity.setPriceType(req.priceType() != null ? priceTypeOf(req.priceType()) : "FIXED");
        entity.setPriceMax(priceMaxOf(entity.getPriceType(), entity.getPrice(), req.priceMax(), true, true));   // M-02
        entity.setIsActive(true);
        entity.setIsVisible(req.isVisible() != null ? req.isVisible() : true);
        entity.setMobileService(req.mobileService() != null ? req.mobileService() : false);
        entity.setVirtualAppointment(req.virtualAppointment() != null ? req.virtualAppointment() : false);
        entity.setTravelFee(req.travelFee());
        entity.setDepositPercent(depositOf(req.depositPercent()));
        entity.setServiceArea(req.serviceArea());
        entity.setBookingInterval(req.bookingInterval() != null ? req.bookingInterval() : 0);
        entity.setPaddingBefore(req.paddingBefore() != null ? req.paddingBefore() : 0);
        entity.setPaddingAfter(req.paddingAfter() != null ? req.paddingAfter() : 0);
        entity.setProcessingDuring(req.processingDuring() != null ? req.processingDuring() : 0);
        entity.setProcessingAfter(req.processingAfter() != null ? req.processingAfter() : 0);
        entity.setAvailableFrom(req.availableFrom());   // #277
        entity.setAvailableTo(req.availableTo());
        entity.setResourceTypeId(req.resourceTypeId());   // #282
        entity.setIsClass(req.isClass() != null ? req.isClass() : false);   // #280
        entity.setMaxParticipants(req.maxParticipants());
        applyClientSettings(entity, req);
        // #93: createdAt/updatedAt are set by @CreatedDate/@LastModifiedDate (AuditingEntityListener).
        ServiceEntity saved = serviceRepository.save(entity);
        syncStaffAssignments(saved.getId(), req.staffIds());
        applyStaffOverrides(saved.getId(), req.staffOverrides());
        saveComboSteps(saved, req);
        return toDto(saved);
    }

    /**
     * Reconcile the service↔staff links to exactly match {@code staffIds}.
     * A null list means "leave assignments untouched" (so callers that don't
     * manage staff don't wipe them); an empty list clears all assignments.
     */
    private void syncStaffAssignments(Long serviceId, List<Long> staffIds) {
        if (staffIds == null) return;
        Set<Long> desired = new HashSet<>(staffIds);
        Set<Long> current = new HashSet<>();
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

    /** The price types every client knows how to show; anything else is a 400, never stored. */
    static final java.util.Set<String> PRICE_TYPES = java.util.Set.of("FIXED", "FROM", "RANGE");

    /** An add-on has one price, no upper end: FIXED or FROM. */
    static String addonPriceTypeOf(String priceType) {
        String t = priceTypeOf(priceType);
        if ("RANGE".equals(t)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "An add-on price is FIXED or FROM");
        }
        return t;
    }

    static String priceTypeOf(String priceType) {
        String t = priceType.trim().toUpperCase(java.util.Locale.ROOT);
        if (!PRICE_TYPES.contains(t)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "priceType must be FIXED, FROM or RANGE");
        }
        return t;
    }

    /**
     * M-02: the stored upper end. Null unless the type is RANGE (a stale one is dropped silently when the type
     * changes; one the caller just sent with another type is a 400). Never below the lower end.
     */
    static BigDecimal priceMaxOf(String priceType, BigDecimal price, BigDecimal max, boolean sentNow) {
        return priceMaxOf(priceType, price, max, sentNow, false);
    }

    /**
     * As above; {@code requireForRange} makes a RANGE without an upper end a 400. It is set on create and
     * whenever an update touches the price, so a range never ends up shown as one exact (minimum) number.
     */
    static BigDecimal priceMaxOf(String priceType, BigDecimal price, BigDecimal max, boolean sentNow,
            boolean requireForRange) {
        if (max == null) {
            if (requireForRange && "RANGE".equalsIgnoreCase(priceType)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "priceMax is required for a RANGE price");
            }
            return null;
        }
        if (!"RANGE".equalsIgnoreCase(priceType)) {
            if (sentNow) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "priceMax applies to RANGE prices only");
            return null;
        }
        if (price != null && max.compareTo(price) < 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "priceMax cannot be below price");
        }
        return max;
    }

    @Transactional
    public ServiceDto updateService(Long id, ServiceCreateRequest req) {
        ServiceEntity entity = serviceRepository.findById(id)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Service not found: " + id));
        // Ownership check: if caller supplies a businessId, it must match the stored one
        if (req.businessId() != null && !req.businessId().equals(entity.getBusinessId())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Not your service");
        }
        if (req.name() != null && !req.name().equalsIgnoreCase(entity.getName())) {
            requireUniqueServiceName(entity.getBusinessId(), req.name(), id);   // #275
        }
        if (req.name() != null) entity.setName(req.name());
        if (req.description() != null) entity.setDescription(req.description());
        if (req.durationMinutes() != null) entity.setDuration(req.durationMinutes());
        if (req.price() != null && req.price().compareTo(BigDecimal.ZERO) < 0) {
            throw new ResponseStatusException(
                HttpStatus.BAD_REQUEST, "Price cannot be negative");
        }
        // FG-W5-10: a price the owner locked on the central price list cannot be changed here.
        if (req.price() != null && Boolean.TRUE.equals(entity.getCentralPriceLocked())
                && (entity.getPrice() == null || req.price().compareTo(entity.getPrice()) != 0)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This price is locked by the central price list");
        }
        if (req.price() != null) entity.setPrice(req.price());
        if (req.categoryId() != null) entity.setCategoryId(req.categoryId());
        if (req.color() != null) entity.setColor(req.color());
        if (req.imageUrl() != null) entity.setImageUrl(com.booksy.platform.storage.ImageStorage.requireUploadUrl(req.imageUrl()));   // #179, SEC-25
        if (req.priceType() != null) entity.setPriceType(priceTypeOf(req.priceType()));
        // M-02: the upper end follows the price type; an explicit one must fit the (new) lower end.
        boolean pricingTouched = req.priceType() != null || req.price() != null || req.priceMax() != null;
        entity.setPriceMax(priceMaxOf(entity.getPriceType(), entity.getPrice(),
                req.priceMax() != null ? req.priceMax() : entity.getPriceMax(), req.priceMax() != null,
                pricingTouched));
        if (req.isVisible() != null) entity.setIsVisible(req.isVisible());
        if (req.mobileService() != null) entity.setMobileService(req.mobileService());
        if (req.virtualAppointment() != null) entity.setVirtualAppointment(req.virtualAppointment());
        if (req.travelFee() != null) entity.setTravelFee(req.travelFee());
        if (req.depositPercent() != null) entity.setDepositPercent(depositOf(req.depositPercent()));
        if (req.serviceArea() != null) entity.setServiceArea(req.serviceArea());
        if (req.bookingInterval() != null) entity.setBookingInterval(req.bookingInterval());
        if (req.paddingBefore() != null) entity.setPaddingBefore(req.paddingBefore());
        if (req.paddingAfter() != null) entity.setPaddingAfter(req.paddingAfter());
        if (req.processingDuring() != null) entity.setProcessingDuring(req.processingDuring());
        if (req.processingAfter() != null) entity.setProcessingAfter(req.processingAfter());
        if (req.availableFrom() != null) entity.setAvailableFrom(req.availableFrom());   // #277
        if (req.availableTo() != null) entity.setAvailableTo(req.availableTo());
        if (req.resourceTypeId() != null) entity.setResourceTypeId(req.resourceTypeId());   // #282
        applyClientSettings(entity, req);
        if (req.isClass() != null) entity.setIsClass(req.isClass());   // #280
        if (req.maxParticipants() != null) {
            // FG-W1-12: a class cannot shrink below the participants already booked into one of
            // its upcoming sessions — someone would lose a seat they hold.
            Integer booked = jdbc.queryForObject(
                    "SELECT COALESCE(MAX(c), 0) FROM (SELECT COUNT(*) AS c FROM appointments"
                            + " WHERE service_id = ? AND appointment_date >= CURRENT_DATE"
                            + " AND status NOT IN ('CANCELLED', 'NO_SHOW')"
                            + " GROUP BY staff_id, appointment_date, start_time) s",
                    Integer.class, entity.getId());
            if (Boolean.TRUE.equals(entity.getIsClass()) && booked != null && req.maxParticipants() < booked) {
                throw new org.springframework.web.server.ResponseStatusException(
                        org.springframework.http.HttpStatus.CONFLICT,
                        "An upcoming session already has " + booked + " participants — capacity can't be lower");
            }
            entity.setMaxParticipants(req.maxParticipants());
        }
        ServiceEntity saved = serviceRepository.save(entity);   // #93: @LastModifiedDate handles updatedAt
        syncStaffAssignments(saved.getId(), req.staffIds());
        applyStaffOverrides(saved.getId(), req.staffOverrides());
        saveComboSteps(saved, req);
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

    /** UI2-HUBA-006: the archived (soft-deleted) services of a business, for the hub's archive filter. */
    @Transactional(readOnly = true)
    public List<ServiceDto> getArchivedServices(Long businessId) {
        return toDtos(serviceRepository.findByBusinessIdAndIsActiveFalse(businessId));
    }

    /** Bring an archived service back. Rejected if an active service already uses the same name. */
    @Transactional
    public ServiceDto restoreService(Long id, Long businessId) {
        ServiceEntity entity = ownedService(id, businessId);
        requireUniqueServiceName(businessId, entity.getName(), id);
        entity.setIsActive(true);
        return toDto(serviceRepository.save(entity));
    }

    /** True when the service appears on any appointment or sale line (history must stay intact). */
    private boolean hasHistory(Long id) {
        Integer n = jdbc.queryForObject(
            "SELECT (SELECT COUNT(*) FROM appointments WHERE service_id = ? OR package_service_id = ?)"
                + " + (SELECT COUNT(*) FROM sale_items WHERE service_id = ?)", Integer.class, id, id, id);
        return n != null && n > 0;
    }

    /** Hard delete: only for a service that was never booked or sold; otherwise 409 (archive instead). */
    @Transactional
    public void deleteServicePermanently(Long id, Long businessId) {
        ServiceEntity entity = ownedService(id, businessId);
        if (hasHistory(id)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "SERVICE_HAS_HISTORY");
        }
        try {
            serviceRepository.delete(entity);
            serviceRepository.flush();
        } catch (org.springframework.dao.DataIntegrityViolationException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "SERVICE_HAS_HISTORY");
        }
    }

    /** Whether a service can be hard-deleted (drives the hub's confirm dialog). */
    @Transactional(readOnly = true)
    public boolean canDeletePermanently(Long id, Long businessId) {
        ownedService(id, businessId);
        return !hasHistory(id);
    }

    private ServiceEntity ownedService(Long id, Long businessId) {
        ServiceEntity entity = serviceRepository.findById(id)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Service not found: " + id));
        if (!businessId.equals(entity.getBusinessId())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Not your service");
        }
        return entity;
    }

    @Transactional
    /** #275: reject a create/rename that collides with another active service's name in the business. */
    private void requireUniqueServiceName(Long businessId, String name, Long excludeId) {
        if (businessId == null || name == null || name.isBlank()) {
            return;
        }
        serviceRepository.findFirstByBusinessIdAndNameIgnoreCaseAndIsActiveTrue(businessId, name.trim())
            .filter(s -> !s.getId().equals(excludeId))
            .ifPresent(s -> {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "A service named \"" + name.trim() + "\" already exists in this business");
            });
    }

    public void assignStaffToService(Long serviceId, Long staffId) {
        // #268: the staff member must be an active member of the service's own business.
        Long serviceBiz = serviceRepository.findById(serviceId).map(ServiceEntity::getBusinessId).orElse(null);
        Long staffBiz = staffDirectory.findStaff(staffId).map(com.booksy.staff.api.StaffInfo::businessId).orElse(null);
        if (serviceBiz != null && (staffBiz == null || !staffBiz.equals(serviceBiz))) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
                "Staff member " + staffId + " is not an active member of this service's business");
        }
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
    public List<Long> getServiceIdsForStaff(Long businessId, Long staffId) {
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
    public void setStaffServices(Long businessId, Long staffId, List<Long> serviceIds) {
        if (serviceIds == null) return;
        // #130: validate the requested ids against the business with a bounded findAllById
        // (request-sized), and read the current links with the join query — no full-catalog load.
        Set<Long> requested = serviceIds.stream()
            .filter(Objects::nonNull).collect(Collectors.toSet());
        Set<Long> desired = requested.isEmpty() ? Set.of()
            : serviceRepository.findAllById(requested).stream()
                .filter(s -> businessId.equals(s.getBusinessId()) && Boolean.TRUE.equals(s.getIsActive()))
                .map(ServiceEntity::getId)
                .collect(Collectors.toSet());
        Set<Long> current = new HashSet<>(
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
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND, "Category not found"));
        // Tenant ownership: the category must belong to the business in the path.
        // The gateway/tenant filter verified the caller owns {businessId}; here we
        // ensure {id} is not another tenant's category (cross-tenant rename/delete).
        if (businessId != null && !businessId.equals(category.getBusinessId())) {
            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN,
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
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND, "Category not found"));
        // Tenant ownership: refuse to delete another tenant's category (which would
        // also unlink that tenant's services below).
        if (businessId != null && !businessId.equals(category.getBusinessId())) {
            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN,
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

    // ── Combo items (salon-hub combo form) ──
    /** The combo's steps in order with the wait after each ({@code visit_package_steps}); empty for a plain service. */
    @Transactional(readOnly = true)
    public List<Map<String, Object>> getComboItems(Long serviceId) {
        return visitPackages == null ? List.of() : visitPackages.comboItems(serviceId);
    }

    /**
     * salon-hub sends a combo as an ordinary service with {@code comboServiceIds} / {@code timeBetweenMinutes};
     * they become the package steps the slot engine plans with (they used to be dropped).
     */
    private void saveComboSteps(ServiceEntity saved, ServiceCreateRequest req) {
        if (visitPackages == null || req.comboServiceIds() == null) return;
        visitPackages.saveFromServiceForm(saved.getBusinessId(), saved.getId(), req.comboServiceIds(),
                req.timeBetweenMinutes());
    }

    // ── Addons ────────────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public List<AddonDto> getAddonsByBusiness(Long businessId) {
        return addonRepository.findByBusinessIdAndIsActiveTrue(businessId)
            .stream().map(this::toAddonDto).toList();
    }

    @Transactional
    public AddonDto createAddon(Long businessId, AddonRequest req) {
        if (req.name() == null || req.name().isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Addon name is required");
        }
        requireNonNegativePrice(req.price());
        Addon addon = new Addon();
        addon.setBusinessId(businessId);
        addon.setName(req.name().trim());
        addon.setDescription(req.description());
        if (req.price() != null) {
            addon.setPrice(req.price());
        }
        if (req.priceType() != null) {
            addon.setPriceType(addonPriceTypeOf(req.priceType()));
        }
        if (req.duration() != null) {   // #272
            addon.setDuration(req.duration());
        }
        addon.setColor(req.color());
        addon.setIsActive(true);
        addon.setIsVisible(true);
        return toAddonDto(addonRepository.save(addon));
    }

    @Transactional
    public AddonDto updateAddon(Long id, Long businessId, AddonRequest req) {
        Addon addon = addonRepository.findById(id)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Addon not found: " + id));
        // #143: null = leave unchanged (partial update).
        requireNonNegativePrice(req.price());
        if (req.name() != null && !req.name().isBlank()) addon.setName(req.name().trim());
        if (req.description() != null) addon.setDescription(req.description());
        if (req.price() != null) addon.setPrice(req.price());
        if (req.priceType() != null) addon.setPriceType(addonPriceTypeOf(req.priceType()));
        if (req.duration() != null) addon.setDuration(req.duration());   // #272
        if (req.color() != null) addon.setColor(req.color());
        if (req.isActive() != null) addon.setIsActive(req.isActive());
        if (req.isVisible() != null) addon.setIsVisible(req.isVisible());
        return toAddonDto(addonRepository.save(addon));
    }

    private static void requireNonNegativePrice(BigDecimal price) {
        if (price != null && price.signum() < 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Addon price cannot be negative");
        }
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
        List<QuickSaleItem> items = quickSaleItemRepository.findByBusinessIdOrderByDisplayOrderAsc(businessId);
        // #274: the item stores a price/duration snapshot from when it was added, which
        // drifts as the underlying service is repriced. Recompute from the live service.
        java.util.Set<Long> serviceIds = items.stream()
            .map(QuickSaleItem::getServiceId).filter(java.util.Objects::nonNull)
            .collect(java.util.stream.Collectors.toSet());
        java.util.Map<Long, ServiceEntity> live = serviceIds.isEmpty() ? java.util.Map.of()
            : serviceRepository.findAllById(serviceIds).stream()
                .collect(java.util.stream.Collectors.toMap(ServiceEntity::getId, java.util.function.Function.identity()));
        return items.stream().map(q -> toQuickSaleItemDto(q, live.get(q.getServiceId()))).toList();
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
            a.getPrice(), a.getPriceType(), a.getDuration(), a.getColor(), a.getIsActive(), a.getIsVisible()
        );
    }

    private QuickSaleItemDto toQuickSaleItemDto(QuickSaleItem q) {
        return toQuickSaleItemDto(q, null);
    }

    /** #274: {@code live} (when present) supplies the current price/duration/name. */
    private QuickSaleItemDto toQuickSaleItemDto(QuickSaleItem q, ServiceEntity live) {
        return new QuickSaleItemDto(
            q.getId(), q.getBusinessId(), q.getServiceId(),
            live != null ? live.getName() : q.getServiceName(),
            q.getServiceType(),
            live != null ? live.getDuration() : q.getDurationMinutes(),
            live != null ? live.getPrice() : q.getPrice(),
            q.getPriceType(),
            q.getColor(), q.getDisplayOrder()
        );
    }

    /**
     * FG-W2-02: set each assigned staff member's own price / duration. A null list leaves
     * them untouched; otherwise a staff member absent from the list (or with both fields
     * empty) goes back to the service's own price and duration.
     */
    private void applyStaffOverrides(Long serviceId, List<StaffServiceOverrideDto> overrides) {
        if (overrides == null) return;
        Map<Long, StaffServiceOverrideDto> byStaff = new HashMap<>();
        for (StaffServiceOverrideDto o : overrides) {
            if (o != null && o.staffId() != null) byStaff.put(o.staffId(), o);
        }
        for (ServiceStaffAssignment a : assignmentRepository.findByServiceId(serviceId)) {
            StaffServiceOverrideDto o = byStaff.get(a.getStaffId());
            java.math.BigDecimal price = o == null ? null : o.price();
            Integer minutes = o == null ? null : o.durationMinutes();
            if (!java.util.Objects.equals(price, a.getPrice()) || !java.util.Objects.equals(minutes, a.getDurationMinutes())) {
                a.setPrice(price);
                a.setDurationMinutes(minutes);
                assignmentRepository.save(a);
            }
        }
    }

    private static List<StaffServiceOverrideDto> overridesOf(List<ServiceStaffAssignment> assignments) {
        return assignments.stream()
            .filter(a -> a.getPrice() != null || a.getDurationMinutes() != null)
            .map(a -> new StaffServiceOverrideDto(a.getStaffId(), a.getPrice(), a.getDurationMinutes()))
            .toList();
    }

    private ServiceDto toDto(ServiceEntity s) {
        String categoryName = s.getCategoryId() != null
            ? categoryRepository.findById(s.getCategoryId()).map(Category::getName).orElse(null)
            : null;
        List<ServiceStaffAssignment> assignments = assignmentRepository.findByServiceId(s.getId());
        List<Long> staffIds = assignments.stream().map(ServiceStaffAssignment::getStaffId).toList();
        return toDto(s, categoryName, staffIds, overridesOf(assignments));
    }

    /**
     * #209: map a whole list of services with a fixed number of queries — one
     * findAllById for the category names, one findByServiceIdIn for the staff links —
     * instead of the 1 + 2N that per-element toDto() would fire.
     */
    private List<ServiceDto> toDtos(List<ServiceEntity> services) {
        if (services.isEmpty()) return List.of();

        Set<Long> categoryIds = services.stream()
            .map(ServiceEntity::getCategoryId).filter(Objects::nonNull)
            .collect(Collectors.toSet());
        Map<Long, String> categoryNames = categoryIds.isEmpty() ? Map.of()
            : categoryRepository.findAllById(categoryIds).stream()
                .collect(Collectors.toMap(Category::getId, Category::getName));

        List<Long> serviceIds = services.stream().map(ServiceEntity::getId).toList();
        Map<Long, List<Long>> staffByService = new HashMap<>();
        Map<Long, List<ServiceStaffAssignment>> assignmentsByService = new HashMap<>();
        for (ServiceStaffAssignment a : assignmentRepository.findByServiceIdIn(serviceIds)) {
            staffByService.computeIfAbsent(a.getServiceId(), k -> new ArrayList<>()).add(a.getStaffId());
            assignmentsByService.computeIfAbsent(a.getServiceId(), k -> new ArrayList<>()).add(a);
        }

        return services.stream()
            .map(s -> toDto(s,
                    s.getCategoryId() != null ? categoryNames.get(s.getCategoryId()) : null,
                    staffByService.getOrDefault(s.getId(), List.of()),
                    overridesOf(assignmentsByService.getOrDefault(s.getId(), List.of()))))
            .toList();
    }

    private ServiceDto toDto(ServiceEntity s, String categoryName, List<Long> staffIds,
                             List<StaffServiceOverrideDto> staffOverrides) {
        return new ServiceDto(
            s.getId(), s.getBusinessId(), s.getCategoryId(), categoryName,
            s.getName(), s.getDescription(), s.getDuration(), s.getPrice(), // maps entity.duration → dto.durationMinutes
            s.getServiceType(), s.getIsActive(), s.getIsVisible(),
            s.getColor(), s.getImageUrl(), s.getPriceType(), staffIds,
            s.getMobileService(), s.getVirtualAppointment(),
            s.getBookingInterval(), s.getPaddingBefore(), s.getPaddingAfter(),
            s.getProcessingDuring(), s.getProcessingAfter(),
            s.getAvailableFrom(), s.getAvailableTo(), s.getResourceTypeId(), s.getIsClass(), s.getMaxParticipants(),
            // Null here on purpose: this mapper serves the salon's own endpoints, where the
            // price in the box has to be the one the salon typed. withOffers() below adds
            // them for the public lists.
            null, null, null, null,
            questionsOf(s.getClientQuestions()), s.getMessageToClient(),
            s.getParallelClients() != null ? s.getParallelClients() : 1,
            s.getTaxRate(), staffOverrides,
            s.getTravelFee(), s.getServiceArea(), s.getDepositPercent(), s.getPriceMax()
        );
    }

    /** W6-01: negative = inherit the business default (stored as null); 0 none, 1-99 deposit, 100 full prepay. */
    private static BigDecimal depositOf(BigDecimal v) {
        return v == null || v.signum() < 0 ? null : v;
    }

    /** Questions, message and parallel clients: only touched when the request carries them. */
    private void applyClientSettings(ServiceEntity entity, ServiceCreateRequest req) {
        if (req.questions() != null) {
            var clean = req.questions().stream()
                    .filter(q -> q != null && q.text() != null && !q.text().isBlank())
                    .map(q -> new com.booksy.catalog.dto.ServiceQuestion(q.text().trim(), Boolean.TRUE.equals(q.required())))
                    .toList();
            try {
                entity.setClientQuestions(clean.isEmpty() ? null : QUESTIONS_JSON.writeValueAsString(clean));
            } catch (Exception e) {
                throw new org.springframework.web.server.ResponseStatusException(
                        org.springframework.http.HttpStatus.BAD_REQUEST, "Invalid questions");
            }
        }
        if (req.messageToClient() != null) {
            entity.setMessageToClient(req.messageToClient().isBlank() ? null : req.messageToClient().trim());
        }
        if (req.parallelClients() != null) entity.setParallelClients(req.parallelClients());
        // Always taken from the request on update: sending none means "use the business rate".
        entity.setTaxRate(req.taxRate());
    }

    private static final com.fasterxml.jackson.databind.ObjectMapper QUESTIONS_JSON =
            new com.fasterxml.jackson.databind.ObjectMapper();

    static List<com.booksy.catalog.dto.ServiceQuestion> questionsOf(String json) {
        if (json == null || json.isBlank()) return List.of();
        try {
            return QUESTIONS_JSON.readValue(json,
                    new com.fasterxml.jackson.core.type.TypeReference<List<com.booksy.catalog.dto.ServiceQuestion>>() {});
        } catch (Exception e) {
            return List.of();
        }
    }

    /**
     * #114: apply each salon offer to a public list of services.
     *
     * <p>One query for the whole list rather than a column on {@link ServiceEntity}: the
     * discount columns (V99) are not mapped by the entity, and mapping them would put a
     * discounted price in front of the salon's own edit form, which is the opposite
     * mistake. Public callers get the payable price; management callers never call this.
     *
     * <p>Rounded to whole units, and the window checked in SQL, so this agrees exactly with
     * {@code ServicePricing.PAYABLE_PRICE} — the expression the booking is priced with. The
     * two disagreeing is how a customer is shown one number and charged another.
     */
    private List<ServiceDto> withOffers(Long businessId, List<ServiceDto> dtos) {
        if (dtos.isEmpty()) return dtos;
        Map<Long, Map<String, Object>> offers = new HashMap<>();
        try {
            jdbc.queryForList(
                    "SELECT id, discount_percent, discount_label, discount_ends_on FROM services "
                    + "WHERE business_id = ? AND discount_percent IS NOT NULL "
                    + "AND (discount_starts_on IS NULL OR discount_starts_on <= CURRENT_DATE) "
                    + "AND (discount_ends_on   IS NULL OR discount_ends_on   >= CURRENT_DATE)",
                    businessId)
                    .forEach(row -> offers.put(((Number) row.get("id")).longValue(), row));
        } catch (Exception e) {
            // An unreadable offer must not empty the menu: the list price is wrong-ish,
            // a blank booking screen is unusable.
            log.warn("Could not read offers for business {}: {}", businessId, e.getMessage());
            return dtos;
        }
        if (offers.isEmpty()) return dtos;

        return dtos.stream().map(dto -> {
            Map<String, Object> offer = offers.get(dto.id());
            if (offer == null || dto.price() == null) return dto;
            BigDecimal off = (BigDecimal) offer.get("discount_percent");
            if (off == null || off.signum() <= 0) return dto;
            BigDecimal payable = dto.price()
                    .multiply(new BigDecimal(100).subtract(off))
                    .divide(new BigDecimal(100), 0, java.math.RoundingMode.HALF_UP);
            java.sql.Date ends = (java.sql.Date) offer.get("discount_ends_on");
            return new ServiceDto(
                dto.id(), dto.businessId(), dto.categoryId(), dto.categoryName(),
                dto.name(), dto.description(), dto.durationMinutes(), payable,
                dto.serviceType(), dto.isActive(), dto.isVisible(),
                dto.color(), dto.imageUrl(), dto.priceType(), dto.staffIds(),
                dto.mobileService(), dto.virtualAppointment(),
                dto.bookingInterval(), dto.paddingBefore(), dto.paddingAfter(),
                dto.processingDuring(), dto.processingAfter(),
                dto.availableFrom(), dto.availableTo(), dto.resourceTypeId(),
                dto.isClass(), dto.maxParticipants(),
                dto.price(), off, (String) offer.get("discount_label"),
                ends == null ? null : ends.toLocalDate(),
                dto.questions(), dto.messageToClient(), dto.parallelClients(), dto.taxRate(),
                dto.staffOverrides(), dto.travelFee(), dto.serviceArea(), dto.depositPercent(), dto.priceMax()
            );
        }).toList();
    }
}
