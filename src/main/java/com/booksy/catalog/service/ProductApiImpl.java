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
    private final com.booksy.catalog.stock.StockService stockService;

    @Override
    public void decrementStock(long productId, int quantity) {
        try {
            productService.decrementStock(productId, quantity);
        } catch (Exception e) {
            log.warn("Failed to decrement stock for product {}: {}", productId, e.toString());
        }
    }

    @Override
    public void restoreStock(long businessId, long productId, int quantity) {
        productService.restoreStock(businessId, productId, quantity);
    }

    @Override
    public void deductForPickup(long businessId, long productId, int quantity, String note) {
        stockService.move(businessId, productId, java.math.BigDecimal.valueOf(-Math.max(1, quantity)), "SALE",
                null, null, null, note);
    }

    @Override
    public void consumeForSale(long businessId, long saleId) {
        try {
            stockService.consumeForSale(businessId, saleId);
        } catch (Exception e) {
            log.warn("Failed to deduct service stock for sale {}: {}", saleId, e.toString());
        }
    }
}
