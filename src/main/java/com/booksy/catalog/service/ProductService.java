package com.booksy.catalog.service;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * Stock: things the salon buys, counts and sells.
 *
 * Separate from add-ons, which are service extras with a price and no quantity. The two
 * shared a page and a table before, so a salon that clicked Inventory to see how much
 * shampoo was left got a list of upgrades it could add to a haircut.
 */
@Service
@RequiredArgsConstructor
public class ProductService {

    private final JdbcTemplate jdbc;

    public List<Map<String, Object>> list(long businessId) {
        return jdbc.queryForList(
                "SELECT p.*, (p.quantity <= p.reorder_level) AS low_stock "
                + "FROM products p WHERE p.business_id = ? ORDER BY p.active DESC, "
                + "(p.quantity <= p.reorder_level) DESC, p.name",
                businessId);
    }

    /** Every movement on one product, newest first — where a count came from. */
    public List<Map<String, Object>> movements(long businessId, long productId) {
        requireOwned(businessId, productId);
        return jdbc.queryForList(
                "SELECT delta, reason, note, created_at FROM stock_movements "
                + "WHERE product_id = ? ORDER BY created_at DESC LIMIT 100",
                productId);
    }

    @Transactional
    public Map<String, Object> create(long businessId, Map<String, Object> body) {
        String name = str(body.get("name"));
        if (name == null || name.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A product needs a name");
        }
        int quantity = intOr(body.get("quantity"), 0);
        Long id = jdbc.queryForObject(
                "INSERT INTO products (business_id, name, sku, brand, cost_price, sale_price, quantity, "
                + "reorder_level, unit) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?) RETURNING id",
                Long.class, businessId, name.trim(), blankToNull(str(body.get("sku"))),
                blankToNull(str(body.get("brand"))), dec(body.get("costPrice")), dec(body.get("salePrice")),
                quantity, intOr(body.get("reorderLevel"), 0), blankToNull(str(body.get("unit"))));
        // The opening count is a delivery like any other; without the row the history
        // starts with a number that appears from nowhere.
        if (quantity > 0) {
            jdbc.update("INSERT INTO stock_movements (product_id, delta, reason, note) VALUES (?, ?, ?, ?)",
                    id, quantity, "DELIVERY", "Opening stock");
        }
        return byId(businessId, id);
    }

    @Transactional
    public Map<String, Object> update(long businessId, long productId, Map<String, Object> body) {
        Map<String, Object> existing = byId(businessId, productId);
        jdbc.update("UPDATE products SET name = ?, sku = ?, brand = ?, cost_price = ?, sale_price = ?, "
                + "reorder_level = ?, unit = ?, active = ?, updated_at = now() WHERE id = ? AND business_id = ?",
                body.containsKey("name") ? str(body.get("name")) : existing.get("name"),
                body.containsKey("sku") ? blankToNull(str(body.get("sku"))) : existing.get("sku"),
                body.containsKey("brand") ? blankToNull(str(body.get("brand"))) : existing.get("brand"),
                body.containsKey("costPrice") ? dec(body.get("costPrice")) : existing.get("cost_price"),
                body.containsKey("salePrice") ? dec(body.get("salePrice")) : existing.get("sale_price"),
                body.containsKey("reorderLevel") ? intOr(body.get("reorderLevel"), 0) : existing.get("reorder_level"),
                body.containsKey("unit") ? blankToNull(str(body.get("unit"))) : existing.get("unit"),
                body.containsKey("active") ? Boolean.TRUE.equals(body.get("active")) : existing.get("active"),
                productId, businessId);
        return byId(businessId, productId);
    }

    /**
     * Moves stock and records why.
     *
     * The quantity is never set directly: a count that can be typed over has no history,
     * and "we are 3 short" then has no answer.
     */
    @Transactional
    public Map<String, Object> move(long businessId, long productId, int delta, String reason, String note) {
        requireOwned(businessId, productId);
        if (delta == 0) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Nothing to move");
        String kind = reason == null || reason.isBlank() ? (delta > 0 ? "DELIVERY" : "USED") : reason.trim().toUpperCase();
        int updated = jdbc.update(
                "UPDATE products SET quantity = quantity + ?, updated_at = now() "
                + "WHERE id = ? AND business_id = ? AND quantity + ? >= 0",
                delta, productId, businessId, delta);
        if (updated == 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "That would take the count below zero. Correct the stock instead.");
        }
        jdbc.update("INSERT INTO stock_movements (product_id, delta, reason, note) VALUES (?, ?, ?, ?)",
                productId, delta, kind, blankToNull(note));
        return byId(businessId, productId);
    }

    @Transactional
    public void delete(long businessId, long productId) {
        requireOwned(businessId, productId);
        jdbc.update("DELETE FROM products WHERE id = ? AND business_id = ?", productId, businessId);
    }

    private Map<String, Object> byId(long businessId, long productId) {
        try {
            return jdbc.queryForMap(
                    "SELECT p.*, (p.quantity <= p.reorder_level) AS low_stock "
                    + "FROM products p WHERE p.id = ? AND p.business_id = ?", productId, businessId);
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Product not found");
        }
    }

    private void requireOwned(long businessId, long productId) {
        byId(businessId, productId);
    }

    private static String str(Object o) {
        return o == null ? null : String.valueOf(o);
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    private static BigDecimal dec(Object o) {
        if (o == null || String.valueOf(o).isBlank()) return BigDecimal.ZERO;
        try {
            return new BigDecimal(String.valueOf(o).trim());
        } catch (NumberFormatException e) {
            return BigDecimal.ZERO;
        }
    }

    private static int intOr(Object o, int fallback) {
        if (o == null) return fallback;
        try {
            return Integer.parseInt(String.valueOf(o).trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }
}
