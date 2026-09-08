package com.booksy.catalog.controller;

import java.util.List;
import java.util.Map;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.booksy.catalog.service.ProductService;

/** Stock, from the salon's side. Under /api/businesses so the tenant filter applies. */
@RestController
@RequestMapping("/api/businesses/{businessId}/products")
@RequiredArgsConstructor
public class ProductController {

    private final ProductService products;

    @GetMapping
    public List<Map<String, Object>> list(@PathVariable long businessId) {
        return products.list(businessId);
    }

    @PostMapping
    public ResponseEntity<Map<String, Object>> create(@PathVariable long businessId,
                                                      @RequestBody Map<String, Object> body) {
        return ResponseEntity.status(HttpStatus.CREATED).body(products.create(businessId, body));
    }

    @PutMapping("/{productId}")
    public Map<String, Object> update(@PathVariable long businessId, @PathVariable long productId,
                                      @RequestBody Map<String, Object> body) {
        return products.update(businessId, productId, body);
    }

    @DeleteMapping("/{productId}")
    public ResponseEntity<Void> delete(@PathVariable long businessId, @PathVariable long productId) {
        products.delete(businessId, productId);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/{productId}/movements")
    public List<Map<String, Object>> movements(@PathVariable long businessId, @PathVariable long productId) {
        return products.movements(businessId, productId);
    }

    /** Body: {"delta": 12, "reason": "DELIVERY", "note": "Invoice 4471"} */
    @PostMapping("/{productId}/movements")
    public Map<String, Object> move(@PathVariable long businessId, @PathVariable long productId,
                                    @RequestBody Map<String, Object> body) {
        int delta = body.get("delta") == null ? 0 : Integer.parseInt(String.valueOf(body.get("delta")).trim());
        return products.move(businessId, productId, delta,
                body.get("reason") == null ? null : String.valueOf(body.get("reason")),
                body.get("note") == null ? null : String.valueOf(body.get("note")));
    }
}
