package com.booksy.catalog.repository;

import com.booksy.catalog.model.ServiceStaffAssignment;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;

public interface ServiceStaffAssignmentRepository extends JpaRepository<ServiceStaffAssignment, Long> {
    List<ServiceStaffAssignment> findByServiceId(Long serviceId);
    List<ServiceStaffAssignment> findByStaffId(Long staffId);
    void deleteByServiceIdAndStaffId(Long serviceId, Long staffId);
    boolean existsByServiceIdAndStaffId(Long serviceId, Long staffId);

    // #209: batch-load assignments for a page of services instead of one query per service.
    List<ServiceStaffAssignment> findByServiceIdIn(Collection<Long> serviceIds);

    // #130: the service ids a staff member is assigned to within one business, as a single
    // join instead of loading the whole active catalog and filtering in memory.
    @Query("SELECT DISTINCT a.serviceId FROM ServiceStaffAssignment a, ServiceEntity s " +
           "WHERE s.id = a.serviceId AND a.staffId = :staffId " +
           "AND s.businessId = :businessId AND s.isActive = true")
    List<Long> findServiceIdsForStaffInBusiness(@Param("businessId") Long businessId,
                                                @Param("staffId") Long staffId);
}
