package com.booksy.catalog.repository;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;

import com.booksy.catalog.model.ResourceType;

public interface ResourceTypeRepository extends JpaRepository<ResourceType, Long> {
    List<ResourceType> findByBusinessIdAndIsActiveTrue(Long businessId);
}
