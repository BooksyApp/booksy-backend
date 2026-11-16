package com.booksy.catalog.stock;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * What stock a service eats, and where the rest of it went.
 *
 * <p>Selling a bottle over the counter decremented it. A colour that gets through 60ml of
 * tube stock decremented nothing — and that is most of what a salon actually consumes, so
 * the stock figure drifted away from the shelf until nobody trusted it.
 *
 * <p>Every change is a movement with a reason on it. A count that looks wrong can then be
 * explained, which is the difference between an inventory system and a number.
 */
@Service
@Slf4j
public class StockService {

    private final JdbcTemplate jdbc;

    public StockService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    // ----- what a service uses -----

    public List<Map<String, Object>> recipe(long businessId, long serviceId) {
        return jdbc.queryForList(
                "SELECT p.public_id AS id, sp.product_id, p.name, p.sku, sp.quantity, p.quantity_on_hand "
                + "FROM service_products sp JOIN products p ON p.id = sp.product_id "
                + "WHERE sp.service_id = ? AND p.business_id = ? ORDER BY p.name",
                serviceId, businessId);
    }

    @Transactional
    public Map<String, Object> setRecipeLine(long businessId, long serviceId, long productId, BigDecimal quantity) {
        Integer owned = jdbc.queryForObject(
                "SELECT COUNT(*) FROM products WHERE id = ? AND business_id = ?",
                Integer.class, productId, businessId);
        if (owned == null || owned == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No such product");
        }
        if (quantity == null || quantity.signum() <= 0) {
            jdbc.update("DELETE FROM service_products WHERE service_id = ? AND product_id = ?", serviceId, productId);
            return Map.of("serviceId", serviceId, "productId", productId, "removed", true);
        }
        jdbc.update(
                "INSERT INTO service_products (service_id, product_id, quantity) VALUES (?,?,?) "
                + "ON CONFLICT (service_id, product_id) DO UPDATE SET quantity = EXCLUDED.quantity",
                serviceId, productId, quantity);
        return Map.of("serviceId", serviceId, "productId", productId, "quantity", quantity);
    }

    /**
     * Take out what the services on a sale used.
     *
     * <p>Called after a sale is recorded, and deliberately forgiving: a checkout must not
     * fail because a product row was deleted or a recipe is wrong. Stock going slightly
     * stale is a nuisance; refusing to take a customer's money is a lost sale.
     */
    @Transactional
    public void consumeForSale(long businessId, long saleId) {
        try {
            List<Map<String, Object>> used = jdbc.queryForList(
                    "SELECT sp.product_id, SUM(sp.quantity * GREATEST(COALESCE(si.quantity, 1), 1)) AS used "
                    + "FROM sale_items si JOIN service_products sp ON sp.service_id = si.service_id "
                    + "WHERE si.sale_id = ? AND COALESCE(si.service_type, 'SERVICE') <> 'PRODUCT' "
                    + "GROUP BY sp.product_id", saleId);

            for (Map<String, Object> row : used) {
                long productId = ((Number) row.get("product_id")).longValue();
                BigDecimal amount = (BigDecimal) row.get("used");
                move(businessId, productId, amount.negate(), "SERVICE", saleId, null, null, null);
            }
        } catch (Exception e) {
            log.warn("Could not deduct service stock for sale {}: {}", saleId, e.getMessage());
        }
    }

    // ----- movements -----

    /**
     * One change, with its reason.
     *
     * <p>Stock is clamped at zero rather than allowed to go negative: a salon that has
     * used more than the system thought it had has a counting problem, and a negative
     * shelf is not a truer answer than an empty one. The movement still records what was
     * actually taken, so the discrepancy is visible.
     */
    @Transactional
    public Map<String, Object> move(long businessId, long productId, BigDecimal change, String reason,
                                    Long saleId, Long appointmentId, Long purchaseOrderId, String note) {
        if (change == null || change.signum() == 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A movement needs an amount");
        }
        jdbc.update(
                "INSERT INTO stock_movements (business_id, product_id, change, reason, sale_id, appointment_id, "
                + "purchase_order_id, note) VALUES (?,?,?,?,?,?,?,?)",
                businessId, productId, change, reason, saleId, appointmentId, purchaseOrderId, note);

        jdbc.update(
                "UPDATE products SET quantity_on_hand = GREATEST(0, quantity_on_hand + ?), updated_at = NOW() "
                + "WHERE id = ? AND business_id = ?",
                change.setScale(0, java.math.RoundingMode.CEILING).intValue(), productId, businessId);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("productId", productId);
        out.put("change", change);
        out.put("reason", reason);
        return out;
    }

    public List<Map<String, Object>> movements(long businessId, Long productId, int limit) {
        return jdbc.queryForList(
                "SELECT m.id, m.product_id, p.name AS product_name, m.change, m.reason, m.sale_id, "
                + "m.note, m.created_at FROM stock_movements m JOIN products p ON p.id = m.product_id "
                + "WHERE m.business_id = ? AND (?::bigint IS NULL OR m.product_id = ?::bigint) "
                + "ORDER BY m.created_at DESC LIMIT ?",
                businessId, productId, productId, Math.min(Math.max(limit, 1), 500));
    }

    /** A stocktake: what was counted becomes the truth, and the difference is a movement. */
    @Transactional
    public Map<String, Object> count(long businessId, long productId, int counted, String note) {
        Integer onHand = jdbc.queryForObject(
                "SELECT quantity_on_hand FROM products WHERE id = ? AND business_id = ?",
                Integer.class, productId, businessId);
        if (onHand == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No such product");
        }
        BigDecimal difference = BigDecimal.valueOf((long) counted - onHand);
        if (difference.signum() != 0) {
            move(businessId, productId, difference, "COUNT", null, null, null, note);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("productId", productId);
        out.put("was", onHand);
        out.put("counted", counted);
        out.put("difference", difference);
        return out;
    }

    // ----- what is about to run out -----

    /**
     * Low stock, and how long it has left.
     *
     * <p>Running out mid-appointment is the exact failure inventory exists to prevent, and
     * a threshold nobody is told about prevents nothing. The weekly rate comes from the
     * movements, so a product that is used constantly warns sooner than one that sits.
     */
    public Map<String, Object> lowStock(long businessId) {
        Map<String, Object> out = new LinkedHashMap<>();

        out.put("items", jdbc.queryForList(
                "SELECT p.id, p.name, p.sku, p.quantity_on_hand, p.low_stock_threshold, "
                + "COALESCE(u.weekly_use, 0) AS weekly_use, "
                + "CASE WHEN COALESCE(u.weekly_use, 0) > 0 "
                + "     THEN ROUND(p.quantity_on_hand / u.weekly_use * 7) ELSE NULL END AS days_left "
                + "FROM products p LEFT JOIN ("
                + "  SELECT product_id, ABS(SUM(change)) / 4.0 AS weekly_use FROM stock_movements "
                + "  WHERE business_id = ? AND change < 0 AND created_at > NOW() - INTERVAL '28 days' "
                + "  GROUP BY product_id"
                + ") u ON u.product_id = p.id "
                + "WHERE p.business_id = ? AND p.is_active "
                + "AND p.quantity_on_hand <= p.low_stock_threshold "
                + "ORDER BY days_left NULLS LAST, p.quantity_on_hand", businessId, businessId));

        out.put("outOfStock", jdbc.queryForObject(
                "SELECT COUNT(*) FROM products WHERE business_id = ? AND is_active AND quantity_on_hand = 0",
                Integer.class, businessId));

        return out;
    }
}
