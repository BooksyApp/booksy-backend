package com.booksy.catalog.service;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.catalog.dto.AddonRequest;
import com.booksy.catalog.dto.ServiceCreateRequest;
import com.booksy.catalog.model.Category;
import com.booksy.catalog.model.ServiceEntity;
import com.booksy.catalog.repository.AddonRepository;
import com.booksy.catalog.repository.CategoryRepository;
import com.booksy.catalog.repository.QuickSaleItemRepository;
import com.booksy.catalog.repository.ServiceRepository;
import com.booksy.catalog.repository.ServiceStaffAssignmentRepository;

/** #200 / #201: catalog writes must stay within the caller's tenant. */
class ServiceCatalogTenantValidationTest {

    private ServiceRepository services;
    private CategoryRepository categories;
    private QuickSaleItemRepository quickSale;
    private AddonRepository addons;
    private ServiceCatalogService svc;

    @BeforeEach
    void setUp() {
        services = mock(ServiceRepository.class);
        categories = mock(CategoryRepository.class);
        quickSale = mock(QuickSaleItemRepository.class);
        addons = mock(AddonRepository.class);
        svc = new ServiceCatalogService(services,
                mock(org.springframework.jdbc.core.JdbcTemplate.class), categories,
                mock(ServiceStaffAssignmentRepository.class), addons, quickSale,
                mock(com.booksy.staff.api.StaffDirectoryApi.class));
        lenient().when(addons.save(any())).thenAnswer(i -> i.getArgument(0));
        lenient().when(services.save(any())).thenAnswer(i -> {
            ServiceEntity e = i.getArgument(0);
            e.setId(1L);
            return e;
        });
        lenient().when(quickSale.findByBusinessIdOrderByDisplayOrderAsc(any())).thenReturn(List.of());
    }

    private ServiceCreateRequest req(Long businessId, Long categoryId) {
        return new ServiceCreateRequest(businessId, categoryId, "Cut", null, 60, new BigDecimal("20.00"),
                "standard", null, null, "FIXED", null, true, false, false, 0, 0, 0, 0, 0, null, null, null, null,
                null, null, null, null, null, null, null, null, null, null, null, null);
    }

    @Test
    void publicListHidesServicesOutsideTheirDateWindow() {
        ServiceEntity live = new ServiceEntity();
        live.setId(1L); live.setBusinessId(1L); live.setName("Always"); live.setDuration(30);
        live.setPrice(new BigDecimal("10")); live.setIsActive(true); live.setIsVisible(true);
        ServiceEntity seasonalPast = new ServiceEntity();
        seasonalPast.setId(2L); seasonalPast.setBusinessId(1L); seasonalPast.setName("Summer only"); seasonalPast.setDuration(30);
        seasonalPast.setPrice(new BigDecimal("10")); seasonalPast.setIsActive(true); seasonalPast.setIsVisible(true);
        seasonalPast.setAvailableFrom(java.time.LocalDate.now().minusMonths(6));
        seasonalPast.setAvailableTo(java.time.LocalDate.now().minusMonths(3));
        when(services.findByBusinessIdAndIsActiveTrueAndIsVisibleTrue(1L))
                .thenReturn(List.of(live, seasonalPast));

        var result = svc.getPublicServicesByBusiness(1L);

        org.assertj.core.api.Assertions.assertThat(result).extracting("name").containsExactly("Always");
    }

    @Test
    @DisplayName("#275: createService rejects a name already used by an active service in the business (409)")
    void createServiceRejectsDuplicateName() {
        ServiceEntity existing = new ServiceEntity();
        existing.setId(42L);
        when(services.findFirstByBusinessIdAndNameIgnoreCaseAndIsActiveTrue(1L, "Cut"))
                .thenReturn(Optional.of(existing));

        assertThatThrownBy(() -> svc.createService(req(1L, null)))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("409");
        verify(services, never()).save(any());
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
    @DisplayName("#143: createAddon rejects a blank name with 400")
    void createAddonRejectsBlankName() {
        assertThatThrownBy(() -> svc.createAddon(1L,
                new AddonRequest("  ", null, new BigDecimal("5.00"), null, null, null, null, null)))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("400");
        verify(addons, never()).save(any());
    }

    @Test
    @DisplayName("#143: createAddon rejects a negative price with 400")
    void createAddonRejectsNegativePrice() {
        assertThatThrownBy(() -> svc.createAddon(1L,
                new AddonRequest("Wax", null, new BigDecimal("-1.00"), null, null, null, null, null)))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("400");
        verify(addons, never()).save(any());
    }

    @Test
    @DisplayName("#143: createAddon persists a valid request and forces active/visible")
    void createAddonPersistsValid() {
        svc.createAddon(1L, new AddonRequest("Scalp massage", "10 min", new BigDecimal("12.50"),
                "FIXED", null, "#abc", null, null));

        org.mockito.ArgumentCaptor<com.booksy.catalog.model.Addon> saved =
                org.mockito.ArgumentCaptor.forClass(com.booksy.catalog.model.Addon.class);
        verify(addons).save(saved.capture());
        org.assertj.core.api.Assertions.assertThat(saved.getValue().getName()).isEqualTo("Scalp massage");
        org.assertj.core.api.Assertions.assertThat(saved.getValue().getIsActive()).isTrue();
        org.assertj.core.api.Assertions.assertThat(saved.getValue().getIsVisible()).isTrue();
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
