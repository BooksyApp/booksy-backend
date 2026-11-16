package com.booksy.catalog.stock;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import org.springframework.web.bind.annotation.*;

import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.PublicIdKind;

/**
 * Stock, what a service consumes of it, and where more of it comes from.
 */
@RestController
@RequestMapping("/api/businesses/{businessId}")
public class StockController {

    private final StockService stock;
    private final SupplierService suppliers;

    public StockController(StockService stock, SupplierService suppliers) {
        this.stock = stock;
        this.suppliers = suppliers;
    }

    // ----- stock -----

    @GetMapping("/stock/low")
    public Map<String, Object> lowStock(@PathVariable long businessId) {
        return stock.lowStock(businessId);
    }

    @GetMapping("/stock/movements")
    public List<Map<String, Object>> movements(@PathVariable long businessId,
                                               @RequestParam(required = false) @IdOf(PublicIdKind.PRODUCT) Long productId,
                                               @RequestParam(defaultValue = "100") int limit) {
        return stock.movements(businessId, productId, limit);
    }

    @PostMapping("/stock/count")
    public Map<String, Object> count(@PathVariable long businessId, @RequestBody CountRequest body) {
        return stock.count(businessId, body.productId(), body.counted(), body.note());
    }

    public record CountRequest(long productId, int counted, String note) {}

    @PostMapping("/stock/adjust")
    public Map<String, Object> adjust(@PathVariable long businessId, @RequestBody AdjustStockRequest body) {
        return stock.move(businessId, body.productId(), body.change(),
                body.reason() != null ? body.reason() : "ADJUSTMENT", null, null, null, body.note());
    }

    public record AdjustStockRequest(long productId, BigDecimal change, String reason, String note) {}

    @GetMapping("/services/{serviceId}/products")
    public List<Map<String, Object>> recipe(@PathVariable long businessId, @PathVariable @IdOf(PublicIdKind.SERVICE) long serviceId) {
        return stock.recipe(businessId, serviceId);
    }

    @PutMapping("/services/{serviceId}/products")
    public Map<String, Object> setRecipe(@PathVariable long businessId, @PathVariable @IdOf(PublicIdKind.SERVICE) long serviceId,
                                         @RequestBody RecipeRequest body) {
        return stock.setRecipeLine(businessId, serviceId, body.productId(), body.quantity());
    }

    public record RecipeRequest(long productId, BigDecimal quantity) {}

    // ----- suppliers and orders -----

    @GetMapping("/suppliers")
    public List<Map<String, Object>> suppliers(@PathVariable long businessId) {
        return suppliers.suppliers(businessId);
    }

    @PostMapping("/suppliers")
    public Map<String, Object> createSupplier(@PathVariable long businessId, @RequestBody Map<String, Object> body) {
        return suppliers.saveSupplier(businessId, null, body);
    }

    @PutMapping("/suppliers/{supplierId}")
    public Map<String, Object> updateSupplier(@PathVariable long businessId, @PathVariable @IdOf(PublicIdKind.SUPPLIER) long supplierId,
                                              @RequestBody Map<String, Object> body) {
        return suppliers.saveSupplier(businessId, supplierId, body);
    }

    @GetMapping("/purchase-orders")
    public List<Map<String, Object>> orders(@PathVariable long businessId,
                                            @RequestParam(required = false) String status) {
        return suppliers.orders(businessId, status);
    }

    @GetMapping("/purchase-orders/suggest")
    public List<Map<String, Object>> suggestOrder(@PathVariable long businessId) {
        return suppliers.suggestOrder(businessId);
    }

    @GetMapping("/purchase-orders/{orderId}")
    public Map<String, Object> order(@PathVariable long businessId, @PathVariable @IdOf(PublicIdKind.PURCHASE_ORDER) long orderId) {
        return suppliers.order(businessId, orderId);
    }

    @PostMapping("/purchase-orders")
    public Map<String, Object> createOrder(@PathVariable long businessId, @RequestBody OrderRequest body) {
        return suppliers.createOrder(businessId, body.supplierId(), body.reference(), body.expectedOn(), body.lines());
    }

    public record OrderRequest(Long supplierId, String reference, String expectedOn,
                               List<Map<String, Object>> lines) {}

    @PostMapping("/purchase-orders/{orderId}/order")
    public Map<String, Object> markOrdered(@PathVariable long businessId, @PathVariable @IdOf(PublicIdKind.PURCHASE_ORDER) long orderId) {
        return suppliers.markOrdered(businessId, orderId);
    }

    @PostMapping("/purchase-orders/{orderId}/receive")
    public Map<String, Object> receive(@PathVariable long businessId, @PathVariable @IdOf(PublicIdKind.PURCHASE_ORDER) long orderId,
                                       @RequestBody ReceiveRequest body) {
        return suppliers.receive(businessId, orderId, body.lines());
    }

    public record ReceiveRequest(List<Map<String, Object>> lines) {}

}
