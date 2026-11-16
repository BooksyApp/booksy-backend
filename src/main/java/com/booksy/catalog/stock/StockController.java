package com.booksy.catalog.stock;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import org.springframework.web.bind.annotation.*;

import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.IdRefs;
import com.booksy.platform.ids.api.IdsOut;
import com.booksy.platform.ids.api.PublicIdKind;
import com.booksy.platform.ids.api.PublicIds;

/**
 * Stock, what a service consumes of it, and where more of it comes from.
 */
@RestController
@RequestMapping("/api/businesses/{businessId}")
@IdsOut(value = PublicIdKind.PRODUCT, nested = {@IdsOut.Nest(key = "items", kind = PublicIdKind.PRODUCT)})
public class StockController {

    private final StockService stock;
    private final SupplierService suppliers;
    private final PublicIds publicIds;

    public StockController(StockService stock, SupplierService suppliers, PublicIds publicIds) {
        this.stock = stock;
        this.suppliers = suppliers;
        this.publicIds = publicIds;
    }

    // ----- stock -----

    @GetMapping("/stock/low")
    public Map<String, Object> lowStock(@PathVariable long businessId) {
        return stock.lowStock(businessId);
    }

    @GetMapping("/stock/movements")
    @IdsOut(PublicIdKind.STOCK_MOVEMENT)
    public List<Map<String, Object>> movements(@PathVariable long businessId,
                                               @RequestParam(required = false) @IdOf(PublicIdKind.PRODUCT) Long productId,
                                               @RequestParam(defaultValue = "100") int limit) {
        return stock.movements(businessId, productId, limit);
    }

    @PostMapping("/stock/count")
    public Map<String, Object> count(@PathVariable long businessId, @RequestBody CountRequest body) {
        return stock.count(businessId, body.productId(), body.counted(), body.note());
    }

    public record CountRequest(@IdOf(PublicIdKind.PRODUCT) long productId, int counted, String note) {}

    @PostMapping("/stock/adjust")
    public Map<String, Object> adjust(@PathVariable long businessId, @RequestBody AdjustStockRequest body) {
        return stock.move(businessId, body.productId(), body.change(),
                body.reason() != null ? body.reason() : "ADJUSTMENT", null, null, null, body.note());
    }

    public record AdjustStockRequest(@IdOf(PublicIdKind.PRODUCT) long productId, BigDecimal change, String reason, String note) {}

    @GetMapping("/services/{serviceId}/products")
    public List<Map<String, Object>> recipe(@PathVariable long businessId, @PathVariable @IdOf(PublicIdKind.SERVICE) long serviceId) {
        return stock.recipe(businessId, serviceId);
    }

    @PutMapping("/services/{serviceId}/products")
    public Map<String, Object> setRecipe(@PathVariable long businessId, @PathVariable @IdOf(PublicIdKind.SERVICE) long serviceId,
                                         @RequestBody RecipeRequest body) {
        return stock.setRecipeLine(businessId, serviceId, body.productId(), body.quantity());
    }

    public record RecipeRequest(@IdOf(PublicIdKind.PRODUCT) long productId, BigDecimal quantity) {}

    // ----- suppliers and orders -----

    @GetMapping("/suppliers")
    @IdsOut(PublicIdKind.SUPPLIER)
    public List<Map<String, Object>> suppliers(@PathVariable long businessId) {
        return suppliers.suppliers(businessId);
    }

    @PostMapping("/suppliers")
    @IdsOut(PublicIdKind.SUPPLIER)
    public Map<String, Object> createSupplier(@PathVariable long businessId, @RequestBody Map<String, Object> body) {
        return suppliers.saveSupplier(businessId, null, body);
    }

    @PutMapping("/suppliers/{supplierId}")
    @IdsOut(PublicIdKind.SUPPLIER)
    public Map<String, Object> updateSupplier(@PathVariable long businessId, @PathVariable @IdOf(PublicIdKind.SUPPLIER) long supplierId,
                                              @RequestBody Map<String, Object> body) {
        return suppliers.saveSupplier(businessId, supplierId, body);
    }

    @GetMapping("/purchase-orders")
    @IdsOut(PublicIdKind.PURCHASE_ORDER)
    public List<Map<String, Object>> orders(@PathVariable long businessId,
                                            @RequestParam(required = false) String status) {
        return suppliers.orders(businessId, status);
    }

    @GetMapping("/purchase-orders/suggest")
    @IdsOut(PublicIdKind.PRODUCT)
    public List<Map<String, Object>> suggestOrder(@PathVariable long businessId) {
        return suppliers.suggestOrder(businessId);
    }

    @GetMapping("/purchase-orders/{orderId}")
    @IdsOut(value = PublicIdKind.PURCHASE_ORDER, nested = {@IdsOut.Nest(key = "lines", kind = PublicIdKind.PURCHASE_ORDER_LINE)})
    public Map<String, Object> order(@PathVariable long businessId, @PathVariable @IdOf(PublicIdKind.PURCHASE_ORDER) long orderId) {
        return suppliers.order(businessId, orderId);
    }

    @PostMapping("/purchase-orders")
    @IdsOut(value = PublicIdKind.PURCHASE_ORDER, nested = {@IdsOut.Nest(key = "lines", kind = PublicIdKind.PURCHASE_ORDER_LINE)})
    public Map<String, Object> createOrder(@PathVariable long businessId, @RequestBody OrderRequest body) {
        return suppliers.createOrder(businessId, body.supplierId(), body.reference(), body.expectedOn(),
                refs(body.lines(), "productId", PublicIdKind.PRODUCT));
    }

    public record OrderRequest(@IdOf(PublicIdKind.SUPPLIER) Long supplierId, String reference, String expectedOn,
                               List<Map<String, Object>> lines) {}

    @PostMapping("/purchase-orders/{orderId}/order")
    @IdsOut(value = PublicIdKind.PURCHASE_ORDER, nested = {@IdsOut.Nest(key = "lines", kind = PublicIdKind.PURCHASE_ORDER_LINE)})
    public Map<String, Object> markOrdered(@PathVariable long businessId, @PathVariable @IdOf(PublicIdKind.PURCHASE_ORDER) long orderId) {
        return suppliers.markOrdered(businessId, orderId);
    }

    @PostMapping("/purchase-orders/{orderId}/receive")
    @IdsOut(value = PublicIdKind.PURCHASE_ORDER, nested = {@IdsOut.Nest(key = "lines", kind = PublicIdKind.PURCHASE_ORDER_LINE)})
    public Map<String, Object> receive(@PathVariable long businessId, @PathVariable @IdOf(PublicIdKind.PURCHASE_ORDER) long orderId,
                                       @RequestBody ReceiveRequest body) {
        return suppliers.receive(businessId, orderId, refs(body.lines(), "lineId", PublicIdKind.PURCHASE_ORDER_LINE));
    }

    public record ReceiveRequest(List<Map<String, Object>> lines) {}


    /**
     * UUID phase 2: the id under {@code key} in each Map line may be the number or the public UUID;
     * the service gets the internal id. Unscoped like @IdOf: the service checks the order/salon.
     */
    private List<Map<String, Object>> refs(List<Map<String, Object>> lines, String key, PublicIdKind kind) {
        if (lines == null) return null;
        List<Map<String, Object>> out = new java.util.ArrayList<>(lines.size());
        for (Map<String, Object> line : lines) {
            Map<String, Object> copy = new java.util.LinkedHashMap<>(line);
            if (line.containsKey(key)) copy.put(key, IdRefs.toId(publicIds, kind, line.get(key)));
            out.add(copy);
        }
        return out;
    }
}
