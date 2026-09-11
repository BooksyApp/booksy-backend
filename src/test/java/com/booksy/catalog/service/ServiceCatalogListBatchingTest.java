package com.booksy.catalog.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.booksy.catalog.dto.ServiceDto;
import com.booksy.catalog.model.Category;
import com.booksy.catalog.model.ServiceEntity;
import com.booksy.catalog.model.ServiceStaffAssignment;
import com.booksy.catalog.repository.AddonRepository;
import com.booksy.catalog.repository.CategoryRepository;
import com.booksy.catalog.repository.QuickSaleItemRepository;
import com.booksy.catalog.repository.ServiceRepository;
import com.booksy.catalog.repository.ServiceStaffAssignmentRepository;

/** #209: listing a business's services must not fire 1 + 2N queries. */
class ServiceCatalogListBatchingTest {

    private ServiceRepository services;
    private CategoryRepository categories;
    private ServiceStaffAssignmentRepository assignments;
    private ServiceCatalogService svc;

    @BeforeEach
    void setUp() {
        services = mock(ServiceRepository.class);
        categories = mock(CategoryRepository.class);
        assignments = mock(ServiceStaffAssignmentRepository.class);
        svc = new ServiceCatalogService(services,
                mock(org.springframework.jdbc.core.JdbcTemplate.class), categories, assignments,
                mock(AddonRepository.class), mock(QuickSaleItemRepository.class),
                mock(com.booksy.staff.api.StaffDirectoryApi.class));
    }

    private static ServiceEntity service(long id, Long categoryId) {
        ServiceEntity s = new ServiceEntity();
        s.setId(id);
        s.setBusinessId(1L);
        s.setCategoryId(categoryId);
        s.setName("Svc " + id);
        s.setDuration(30);
        s.setIsActive(true);
        s.setIsVisible(true);
        return s;
    }

    @Test
    void listUsesBatchLookupsNotPerServiceQueries() {
        when(services.findByBusinessIdAndIsActiveTrue(1L))
                .thenReturn(List.of(service(10, 100L), service(11, 100L), service(12, null)));
        Category cat = new Category();
        cat.setId(100L);
        cat.setName("Hair");
        when(categories.findAllById(any())).thenReturn(List.of(cat));
        ServiceStaffAssignment a = new ServiceStaffAssignment();
        a.setServiceId(10L);
        a.setStaffId(7L);
        when(assignments.findByServiceIdIn(any())).thenReturn(List.of(a));

        List<ServiceDto> dtos = svc.getServicesByBusiness(1L);

        assertThat(dtos).hasSize(3);
        assertThat(dtos.get(0).categoryName()).isEqualTo("Hair");
        assertThat(dtos.get(0).staffIds()).containsExactly(7L);
        assertThat(dtos.get(2).categoryName()).isNull();

        // exactly one batched call each; the per-service methods are never used
        verify(categories, times(1)).findAllById(any());
        verify(assignments, times(1)).findByServiceIdIn(any());
        verify(categories, never()).findById(anyLong());
        verify(assignments, never()).findByServiceId(anyLong());
    }
}
