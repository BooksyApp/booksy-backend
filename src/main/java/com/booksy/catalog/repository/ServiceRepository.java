package com.booksy.catalog.repository;

import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;

import com.booksy.catalog.model.ServiceEntity;

public interface ServiceRepository extends JpaRepository<ServiceEntity, Long> {
    List<ServiceEntity> findByBusinessId(Long businessId);
    List<ServiceEntity> findByBusinessIdAndIsActiveTrue(Long businessId);
    List<ServiceEntity> findByBusinessIdAndIsActiveFalse(Long businessId);
    // Customer-facing list: active AND visible (hidden services are admin-only).
    List<ServiceEntity> findByBusinessIdAndIsActiveTrueAndIsVisibleTrue(Long businessId);
    Optional<ServiceEntity> findByIdAndIsActiveTrue(Long id);
    List<ServiceEntity> findByBusinessIdAndCategoryIdAndIsActiveTrue(Long businessId, Long categoryId);
    List<ServiceEntity> findByCategoryIdAndIsActiveTrue(Long categoryId);
    List<ServiceEntity> findByCategoryId(Long categoryId);

    // #275: an active service with the same (case-insensitive) name already in this business.
    Optional<ServiceEntity> findFirstByBusinessIdAndNameIgnoreCaseAndIsActiveTrue(Long businessId, String name);
}
