package com.booksy.catalog.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.catalog.model.ServiceEntity;
import com.booksy.catalog.repository.AddonRepository;
import com.booksy.catalog.repository.CategoryRepository;
import com.booksy.catalog.repository.QuickSaleItemRepository;
import com.booksy.catalog.repository.ServiceRepository;
import com.booksy.catalog.repository.ServiceStaffAssignmentRepository;

/** UI2-HUBA-006: hard delete only without history; restore is tenant-scoped. */
class ServiceArchiveTest {
    private ServiceRepository services;
    private JdbcTemplate jdbc;
    private ServiceCatalogService svc;

    @BeforeEach
    void setUp() {
        services = mock(ServiceRepository.class);
        jdbc = mock(JdbcTemplate.class);
        svc = new ServiceCatalogService(services, jdbc, mock(CategoryRepository.class),
                mock(ServiceStaffAssignmentRepository.class), mock(AddonRepository.class),
                mock(QuickSaleItemRepository.class), mock(com.booksy.staff.api.StaffDirectoryApi.class));
        ServiceEntity e = new ServiceEntity();
        e.setId(5L);
        e.setBusinessId(1L);
        e.setName("Cut");
        when(services.findById(5L)).thenReturn(Optional.of(e));
    }

    @Test
    void hardDeleteBlockedWhenBooked() {
        when(jdbc.queryForObject(any(String.class), any(Class.class), anyLong(), anyLong(), anyLong())).thenReturn(2);
        assertThatThrownBy(() -> svc.deleteServicePermanently(5L, 1L))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("SERVICE_HAS_HISTORY");
        verify(services, never()).delete(any());
    }

    @Test
    void hardDeleteAllowedWhenNeverUsed() {
        when(jdbc.queryForObject(any(String.class), any(Class.class), anyLong(), anyLong(), anyLong())).thenReturn(0);
        svc.deleteServicePermanently(5L, 1L);
        verify(services).delete(any());
        assertThat(svc.canDeletePermanently(5L, 1L)).isTrue();
    }

    @Test
    void otherTenantForbidden() {
        assertThatThrownBy(() -> svc.restoreService(5L, 2L)).isInstanceOf(ResponseStatusException.class);
    }
}
