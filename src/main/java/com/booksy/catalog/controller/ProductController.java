package com.booksy.catalog.controller;

import java.util.List;

import jakarta.validation.Valid;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import com.booksy.catalog.dto.ProductDto;
import com.booksy.catalog.dto.ProductRequest;
import com.booksy.catalog.service.ProductService;
import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.IdsOut;
import com.booksy.platform.ids.api.PublicIdKind;

/** #290: real retail-product/stock management — CRUD plus a low-stock view. */
@RestController
@RequestMapping("/api/products")
@RequiredArgsConstructor
@IdsOut(PublicIdKind.PRODUCT)
public class ProductController {

    private final ProductService service;

    @GetMapping("/business/{businessId}")
    public List<ProductDto> getByBusiness(@PathVariable Long businessId) {
        return service.getByBusiness(businessId);
    }

    @GetMapping("/business/{businessId}/low-stock")
    public List<ProductDto> getLowStock(@PathVariable Long businessId) {
        return service.getLowStock(businessId);
    }

    @PostMapping("/business/{businessId}")
    @ResponseStatus(HttpStatus.CREATED)
    public ProductDto create(@PathVariable Long businessId, @Valid @RequestBody ProductRequest body) {
        return service.create(businessId, body);
    }

    @PutMapping("/{id}/business/{businessId}")
    public ProductDto update(@PathVariable @IdOf(PublicIdKind.PRODUCT) Long id, @PathVariable Long businessId, @Valid @RequestBody ProductRequest body) {
        return service.update(id, businessId, body);
    }

    @DeleteMapping("/{id}/business/{businessId}")
    public void delete(@PathVariable @IdOf(PublicIdKind.PRODUCT) Long id, @PathVariable Long businessId) {
        service.delete(id, businessId);
    }
}
