package com.booksy.catalog.service;

import com.booksy.catalog.dto.ServiceCreateRequest;
import com.booksy.catalog.model.Category;
import com.booksy.catalog.model.ServiceEntity;
import com.booksy.catalog.repository.AddonRepository;
import com.booksy.catalog.repository.CategoryRepository;
import com.booksy.catalog.repository.ServiceRepository;
import com.booksy.catalog.repository.ServiceStaffAssignmentRepository;
import com.booksy.catalog.repository.QuickSaleItemRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** #200 / #201: catalog writes must stay within the caller's tenant. */
class ServiceCatalogTenantValidationTest {

    private ServiceRepository services;
    private CategoryRepository categories;
    private QuickSaleItemRepository quickSale;
    private ServiceCatalogService svc;

    @BeforeEach
    void setUp() {
        services = mock(ServiceRepository.class);
        categories = mock(CategoryRepository.class);
        quickSale = mock(QuickSaleItemRepository.class);
        svc = new ServiceCatalogService(services, categories,
                mock(ServiceStaffAssignmentRepository.class), mock(AddonRepository.class), quickSale);
        lenient().when(services.save(any())).thenAnswer(i -> {
            ServiceEntity e = i.getArgument(0);
            e.setId(1L);
            return e;
        });
        lenient().when(quickSale.findByBusinessIdOrderByDisplayOrderAsc(any())).thenReturn(List.of());
    }

    private ServiceCreateRequest req(Long businessId, Long categoryId) {
        return new ServiceCreateRequest(businessId, categoryId, "Cut", null, 60, new BigDecimal("20.00"),
                "standard", null, "FIXED", null, true, false, false, 0, 0, 0, 0, 0);
    }

    @Test
    @DisplayName("#201: createService rejects a categoryId owned by another business (422)")
    void createServiceRejectsForeignCategory() {
        Category foreign = new Category();
        foreign.setId(9L);
        foreign.setBusinessId(999L);
        when(categories.findById(9L)).thenReturn(Optional.of(foreign));

        assertThatThrownBy(() -> svc.createService(req(1L, 9L)))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("422");
    }

    @Test
    @DisplayName("#201: a category owned by the same business is accepted")
    void createServiceAcceptsOwnCategory() {
        Category own = new Category();
        own.setId(5L);
        own.setBusinessId(1L);
        when(categories.findById(5L)).thenReturn(Optional.of(own));

        assertThatCode(() -> svc.createService(req(1L, 5L))).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("#182: deleteCategory soft-deletes (is_active=false) instead of removing the row")
    void deleteCategoryIsSoftDelete() {
        Category own = new Category();
        own.setId(5L);
        own.setBusinessId(1L);
        when(categories.findById(5L)).thenReturn(Optional.of(own));
        when(services.findByCategoryId(5L)).thenReturn(List.of());

        svc.deleteCategory(5L, 1L);

        org.mockito.ArgumentCaptor<Category> saved = org.mockito.ArgumentCaptor.forClass(Category.class);
        verify(categories).save(saved.capture());
        org.assertj.core.api.Assertions.assertThat(saved.getValue().getIsActive()).isFalse();
        verify(categories, never()).deleteById(any());
    }

    @Test
    @DisplayName("#200: updateQuickSaleItems skips a serviceId that belongs to another business")
    void quickSaleSkipsForeignService() {
        ServiceEntity foreign = new ServiceEntity();
        foreign.setId(7L);
        foreign.setBusinessId(999L);
        when(services.findById(7L)).thenReturn(Optional.of(foreign));

        svc.updateQuickSaleItems(1L, List.of(7L));

        verify(quickSale, never()).save(any());
    }
}
