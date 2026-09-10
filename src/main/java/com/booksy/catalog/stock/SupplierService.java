package com.booksy.catalog.stock;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * Where stock comes back from.
 *
 * <p>Stock went down and nothing knew how it went back up, so the only way to correct a
 * shelf was to type a new number over the old one — which is a guess wearing the clothes
 * of a fact.
 */
@Service
public class SupplierService {

    private final JdbcTemplate jdbc;
    private final StockService stock;

    public SupplierService(JdbcTemplate jdbc, StockService stock) {
        this.jdbc = jdbc;
        this.stock = stock;
    }

    // ----- suppliers -----

    public List<Map<String, Object>> suppliers(long businessId) {
        return jdbc.queryForList(
                "SELECT id, name, contact_name, email, phone, account_number, is_active "
                + "FROM suppliers WHERE business_id = ? ORDER BY is_active DESC, name", businessId);
    }

    @Transactional
    public Map<String, Object> saveSupplier(long businessId, Long id, Map<String, Object> body) {
        if (id == null) {
            Long newId = jdbc.queryForObject(
                    "INSERT INTO suppliers (business_id, name, contact_name, email, phone, account_number, notes) "
                    + "VALUES (?,?,?,?,?,?,?) RETURNING id", Long.class,
                    businessId, body.get("name"), body.get("contactName"), body.get("email"),
                    body.get("phone"), body.get("accountNumber"), body.get("notes"));
            return jdbc.queryForMap("SELECT * FROM suppliers WHERE id = ?", newId);
        }
        int rows = jdbc.update(
                "UPDATE suppliers SET name = COALESCE(?, name), contact_name = COALESCE(?, contact_name), "
                + "email = COALESCE(?, email), phone = COALESCE(?, phone), "
                + "account_number = COALESCE(?, account_number), notes = COALESCE(?, notes), "
                + "is_active = COALESCE(?, is_active) WHERE id = ? AND business_id = ?",
                body.get("name"), body.get("contactName"), body.get("email"), body.get("phone"),
                body.get("accountNumber"), body.get("notes"), body.get("isActive"), id, businessId);
        if (rows == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No such supplier");
        }
        return jdbc.queryForMap("SELECT * FROM suppliers WHERE id = ?", id);
    }

    // ----- orders -----

    public List<Map<String, Object>> orders(long businessId, String status) {
        return jdbc.queryForList(
                "SELECT o.id, o.reference, o.status, o.ordered_on, o.expected_on, o.received_on, o.total_amount, "
                + "s.name AS supplier_name, "
                + "(SELECT COUNT(*) FROM purchase_order_lines l WHERE l.order_id = o.id) AS lines "
                + "FROM purchase_orders o LEFT JOIN suppliers s ON s.id = o.supplier_id "
                + "WHERE o.business_id = ? AND (?::varchar IS NULL OR o.status = ?::varchar) "
                + "ORDER BY COALESCE(o.ordered_on, o.created_at::date) DESC LIMIT 200",
                businessId, status, status);
    }

    public Map<String, Object> order(long businessId, long orderId) {
        Map<String, Object> order;
        try {
            order = jdbc.queryForMap(
                    "SELECT o.*, s.name AS supplier_name FROM purchase_orders o "
                    + "LEFT JOIN suppliers s ON s.id = o.supplier_id WHERE o.id = ? AND o.business_id = ?",
                    orderId, businessId);
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No such order");
        }
        order.put("lines", jdbc.queryForList(
                "SELECT l.id, l.product_id, p.name AS product_name, p.sku, l.quantity, l.received, l.unit_cost "
                + "FROM purchase_order_lines l JOIN products p ON p.id = l.product_id "
                + "WHERE l.order_id = ? ORDER BY p.name", orderId));
        return order;
    }

    @Transactional
    public Map<String, Object> createOrder(long businessId, Long supplierId, String reference,
                                           String expectedOn, List<Map<String, Object>> lines) {
        Long orderId = jdbc.queryForObject(
                "INSERT INTO purchase_orders (business_id, supplier_id, reference, expected_on) "
                + "VALUES (?,?,?,?::date) RETURNING id",
                Long.class, businessId, supplierId, reference, expectedOn);

        BigDecimal total = BigDecimal.ZERO;
        for (Map<String, Object> line : lines != null ? lines : List.<Map<String, Object>>of()) {
            BigDecimal quantity = decimal(line.get("quantity"));
            BigDecimal cost = decimal(line.get("unitCost"));
            if (quantity.signum() <= 0) {
                continue;
            }
            jdbc.update(
                    "INSERT INTO purchase_order_lines (order_id, product_id, quantity, unit_cost) VALUES (?,?,?,?)",
                    orderId, ((Number) line.get("productId")).longValue(), quantity, cost);
            total = total.add(quantity.multiply(cost));
        }
        jdbc.update("UPDATE purchase_orders SET total_amount = ? WHERE id = ?", total, orderId);
        return order(businessId, orderId);
    }

    /**
     * Suggest what to order: everything at or under its threshold, in the quantity that
     * takes it back to a month's use. The point of tracking stock is not having to think
     * about this.
     */
    public List<Map<String, Object>> suggestOrder(long businessId) {
        return jdbc.queryForList(
                "SELECT p.id AS product_id, p.name, p.sku, p.quantity_on_hand, p.low_stock_threshold, "
                + "GREATEST(p.low_stock_threshold * 2 - p.quantity_on_hand, 1) AS suggested "
                + "FROM products p WHERE p.business_id = ? AND p.is_active "
                + "AND p.quantity_on_hand <= p.low_stock_threshold ORDER BY p.quantity_on_hand", businessId);
    }

    @Transactional
    public Map<String, Object> markOrdered(long businessId, long orderId) {
        int rows = jdbc.update(
                "UPDATE purchase_orders SET status = 'ORDERED', ordered_on = COALESCE(ordered_on, CURRENT_DATE) "
                + "WHERE id = ? AND business_id = ? AND status = 'DRAFT'", orderId, businessId);
        if (rows == 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "That order is not a draft");
        }
        return order(businessId, orderId);
    }

    /**
     * Book a delivery in. Each line records what actually turned up, which is how a
     * part-delivery stays a fact rather than becoming an edit to what was ordered — and
     * every unit received is a stock movement, so the shelf and the paperwork agree.
     */
    @Transactional
    public Map<String, Object> receive(long businessId, long orderId, List<Map<String, Object>> received) {
        Map<String, Object> order = order(businessId, orderId);
        if ("RECEIVED".equals(String.valueOf(order.get("status")))
                || "CANCELLED".equals(String.valueOf(order.get("status")))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "That order is closed");
        }

        for (Map<String, Object> line : received != null ? received : List.<Map<String, Object>>of()) {
            long lineId = ((Number) line.get("lineId")).longValue();
            BigDecimal quantity = decimal(line.get("quantity"));
            if (quantity.signum() <= 0) {
                continue;
            }
            Map<String, Object> row;
            try {
                row = jdbc.queryForMap(
                        "SELECT product_id, quantity, received FROM purchase_order_lines WHERE id = ? AND order_id = ?",
                        lineId, orderId);
            } catch (Exception e) {
                continue;
            }
            jdbc.update("UPDATE purchase_order_lines SET received = received + ? WHERE id = ?", quantity, lineId);
            stock.move(businessId, ((Number) row.get("product_id")).longValue(), quantity, "DELIVERY",
                    null, null, orderId, "Order #" + orderId);
        }

        // Fully received only when every line is. Anything else is PARTIAL, which is a
        // state a salon chasing a supplier needs to be able to see.
        Integer outstanding = jdbc.queryForObject(
                "SELECT COUNT(*) FROM purchase_order_lines WHERE order_id = ? AND received < quantity",
                Integer.class, orderId);
        String status = outstanding != null && outstanding == 0 ? "RECEIVED" : "PARTIAL";
        jdbc.update(
                "UPDATE purchase_orders SET status = ?, received_on = CASE WHEN ? = 'RECEIVED' "
                + "THEN CURRENT_DATE ELSE received_on END WHERE id = ?", status, status, orderId);

        return order(businessId, orderId);
    }

    private static BigDecimal decimal(Object value) {
        if (value instanceof BigDecimal d) return d;
        if (value instanceof Number n) return BigDecimal.valueOf(n.doubleValue());
        if (value instanceof String str && !str.isBlank()) {
            try {
                return new BigDecimal(str.trim());
            } catch (NumberFormatException e) {
                return BigDecimal.ZERO;
            }
        }
        return BigDecimal.ZERO;
    }

    static Map<String, Object> ok(String key, Object value) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put(key, value);
        return out;
    }
}
