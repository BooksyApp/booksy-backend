package com.booksy.catalog.api;

import java.util.List;
import java.util.Optional;

/**
 * Published, in-process surface of the catalog module for other modules to depend on.
 *
 * This is the only part of {@code com.booksy.catalog} that the module-boundary
 * ArchUnit rule allows another module to import — see {@code ModuleBoundariesTest}.
 * Cross-module callers get here through the Spring bean, never through
 * {@code catalog.service.*} or {@code catalog.repository.*} directly.
 */
public interface ServiceCatalogApi {

    /** The scheduling-relevant facts about a service, or empty if there is no such service. */
    Optional<ServiceInfo> findService(long serviceId);

    /** Ids of the staff assigned to perform a service (empty if none / unknown service). */
    List<Long> assignedStaffIds(long serviceId);

    /** FG-W2-02: staff-specific price/duration for a service (only rows that set at least one). */
    default List<StaffServiceOverride> staffOverrides(long serviceId) {
        return List.of();
    }
}
