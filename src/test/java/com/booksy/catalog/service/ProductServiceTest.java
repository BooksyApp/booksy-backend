package com.booksy.catalog.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.catalog.dto.ProductDto;
import com.booksy.catalog.dto.ProductRequest;
import com.booksy.catalog.model.Product;
import com.booksy.catalog.repository.ProductRepository;

/** #290: real retail product/stock management. */
class ProductServiceTest {

    private final ProductRepository repo = mock(ProductRepository.class);
    private final ProductService svc = new ProductService(repo);

    @Test
    void createRequiresAName() {
        assertThatThrownBy(() -> svc.create(1L, new ProductRequest(null, null, null, null, null, null)))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("400");
    }

    @Test
    void createDefaultsQuantityAndThreshold() {
        when(repo.save(any(Product.class))).thenAnswer(i -> {
            Product p = i.getArgument(0);
            p.setId(1L);
            return p;
        });

        ProductDto out = svc.create(1L, new ProductRequest("Shampoo", "SKU-1", new BigDecimal("12.00"), null, null, null));

        assertThat(out.quantityOnHand()).isEqualTo(0);
        assertThat(out.lowStockThreshold()).isEqualTo(5);
        assertThat(out.isActive()).isTrue();
    }

    @Test
    void decrementStockClampsAtZero() {
        Product p = Product.builder().id(1L).businessId(1L).name("Shampoo").quantityOnHand(3).lowStockThreshold(5).isActive(true).build();
        when(repo.findById(1L)).thenReturn(Optional.of(p));

        svc.decrementStock(1L, 10);

        ArgumentCaptor<Product> saved = ArgumentCaptor.forClass(Product.class);
        verify(repo).save(saved.capture());
        assertThat(saved.getValue().getQuantityOnHand()).isZero();
    }

    @Test
    void decrementStockOnUnknownProductIsANoOp() {
        when(repo.findById(99L)).thenReturn(Optional.empty());

        svc.decrementStock(99L, 5);   // must not throw

        org.mockito.Mockito.verify(repo, org.mockito.Mockito.never()).save(any());
    }

    @Test
    void updatingAnotherBusinessesProductIs403() {
        Product p = Product.builder().id(1L).businessId(1L).name("Shampoo").build();
        when(repo.findById(1L)).thenReturn(Optional.of(p));

        assertThatThrownBy(() -> svc.update(1L, 2L, new ProductRequest("New", null, null, null, null, null)))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("403");
    }

    @Test
    void deleteSoftDeletesRatherThanRemoving() {
        Product p = Product.builder().id(1L).businessId(1L).name("Shampoo").isActive(true).build();
        when(repo.findById(1L)).thenReturn(Optional.of(p));
        when(repo.save(any(Product.class))).thenAnswer(i -> i.getArgument(0));

        svc.delete(1L, 1L);

        assertThat(p.isActive()).isFalse();
        verify(repo).save(p);
    }

    @Test
    void lowStockListDelegatesToTheRepositoryQuery() {
        Product p = Product.builder().id(1L).businessId(1L).name("Shampoo").quantityOnHand(1).lowStockThreshold(5).isActive(true).build();
        when(repo.findLowStockByBusinessId(1L)).thenReturn(List.of(p));

        List<ProductDto> out = svc.getLowStock(1L);

        assertThat(out).hasSize(1);
        assertThat(out.get(0).lowStock()).isTrue();
    }
}
