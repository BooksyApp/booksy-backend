package com.booksy.catalog.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import com.booksy.catalog.api.ProductApi;

@Service
@RequiredArgsConstructor
@Slf4j
public class ProductApiImpl implements ProductApi {

    private final ProductService productService;

    @Override
    public void decrementStock(long productId, int quantity) {
        try {
            productService.decrementStock(productId, quantity);
        } catch (Exception e) {
            log.warn("Failed to decrement stock for product {}: {}", productId, e.toString());
        }
    }
}
