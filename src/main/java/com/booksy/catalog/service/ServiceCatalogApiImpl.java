package com.booksy.catalog.service;

import java.util.List;
import java.util.Optional;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.booksy.catalog.api.ServiceCatalogApi;
import com.booksy.catalog.api.ServiceInfo;
import com.booksy.catalog.model.ServiceEntity;
import com.booksy.catalog.repository.ServiceRepository;
import com.booksy.catalog.repository.ServiceStaffAssignmentRepository;

/**
 * In-process implementation of {@link ServiceCatalogApi}. Thin adapter over the
 * catalog repositories — no HTTP, no other module.
 */
@Service
@RequiredArgsConstructor
public class ServiceCatalogApiImpl implements ServiceCatalogApi {

    private final ServiceRepository serviceRepository;
    private final ServiceStaffAssignmentRepository assignmentRepository;

    private static int i(Integer v) {
        return v != null ? v : 0;
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<ServiceInfo> findService(long serviceId) {
        return serviceRepository.findById(serviceId).map(ServiceCatalogApiImpl::toInfo);
    }

    @Override
    @Transactional(readOnly = true)
    public List<Long> assignedStaffIds(long serviceId) {
        return assignmentRepository.findByServiceId(serviceId).stream()
                .map(a -> a.getStaffId())
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<com.booksy.catalog.api.StaffServiceOverride> staffOverrides(long serviceId) {
        return assignmentRepository.findByServiceId(serviceId).stream()
                .filter(a -> a.getPrice() != null || a.getDurationMinutes() != null)
                .map(a -> new com.booksy.catalog.api.StaffServiceOverride(
                        a.getStaffId(), a.getPrice(), a.getDurationMinutes()))
                .toList();
    }

    private static ServiceInfo toInfo(ServiceEntity s) {
        int duration = s.getDuration() != null ? s.getDuration() : 60;
        return new ServiceInfo(
                s.getId(),
                s.getBusinessId(),
                s.getName(),
                duration,
                i(s.getBookingInterval()),
                i(s.getPaddingBefore()),
                i(s.getPaddingAfter()),
                i(s.getProcessingDuring()),
                i(s.getProcessingAfter()),
                s.getParallelClients() != null ? s.getParallelClients() : 1);
    }
}
