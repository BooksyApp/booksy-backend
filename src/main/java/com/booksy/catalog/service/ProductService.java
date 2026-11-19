package com.booksy.catalog.service;

import java.util.List;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.catalog.dto.ProductDto;
import com.booksy.catalog.dto.ProductRequest;
import com.booksy.catalog.model.Product;
import com.booksy.catalog.repository.ProductRepository;

/** #290: CRUD + stock behind {@link com.booksy.catalog.controller.ProductController}. */
@Service
@RequiredArgsConstructor
public class ProductService {

    private final ProductRepository repository;

    public List<ProductDto> getByBusiness(Long businessId) {
        return repository.findByBusinessIdAndIsActiveTrue(businessId).stream().map(ProductService::toDto).toList();
    }

    public List<ProductDto> getLowStock(Long businessId) {
        return repository.findLowStockByBusinessId(businessId).stream().map(ProductService::toDto).toList();
    }

    @Transactional
    public ProductDto create(Long businessId, ProductRequest req) {
        if (req.name() == null || req.name().isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "name is required");
        }
        Product p = Product.builder()
                .businessId(businessId)
                .name(req.name())
                .sku(req.sku())
                .price(req.price() != null ? req.price() : java.math.BigDecimal.ZERO)
                .quantityOnHand(req.quantityOnHand() != null ? req.quantityOnHand() : 0)
                .lowStockThreshold(req.lowStockThreshold() != null ? req.lowStockThreshold() : 5)
                .isActive(req.isActive() == null || req.isActive())
                .build();
        return toDto(repository.save(p));
    }

    @Transactional
    public ProductDto update(Long id, Long businessId, ProductRequest req) {
        Product p = find(id, businessId);
        if (req.name() != null) p.setName(req.name());
        if (req.sku() != null) p.setSku(req.sku());
        if (req.price() != null) p.setPrice(req.price());
        if (req.quantityOnHand() != null) p.setQuantityOnHand(req.quantityOnHand());
        if (req.lowStockThreshold() != null) p.setLowStockThreshold(req.lowStockThreshold());
        if (req.isActive() != null) p.setActive(req.isActive());
        return toDto(repository.save(p));
    }

    @Transactional
    public void delete(Long id, Long businessId) {
        Product p = find(id, businessId);
        p.setActive(false);   // soft delete — matches Addon's isActive convention
        repository.save(p);
    }

    /**
     * #290: called from the `booking` module (via {@code ProductApi}) when a sale line
     * item sells a product — decrements stock, clamped at 0. Never throws: a checkout
     * must never fail because inventory bookkeeping has a hiccup (same principle as
     * every other cross-module side-effect this session — the sale is the truth, stock
     * sync is best-effort).
     */
    @Transactional
    public void decrementStock(long productId, int quantity) {
        repository.findById(productId).ifPresent(p -> {
            p.setQuantityOnHand(Math.max(0, p.getQuantityOnHand() - quantity));
            repository.save(p);
        });
    }

    /** FG-W6-08: a refunded product goes back on the shelf. Tenant-checked; throws if not this salon's. */
    @Transactional
    public void restoreStock(long businessId, long productId, int quantity) {
        Product p = find(productId, businessId);
        p.setQuantityOnHand(p.getQuantityOnHand() + Math.max(1, quantity));
        repository.save(p);
    }

    private Product find(Long id, Long businessId) {
        Product p = repository.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Product not found"));
        if (!p.getBusinessId().equals(businessId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "This product belongs to a different business");
        }
        return p;
    }

    private static ProductDto toDto(Product p) {
        return new ProductDto(p.getId(), p.getBusinessId(), p.getName(), p.getSku(), p.getPrice(),
                p.getQuantityOnHand(), p.getLowStockThreshold(), p.isActive(), p.isLowStock());
    }
}
