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
        return moveAt(businessId, productId, null, change, reason, saleId, appointmentId, purchaseOrderId, note);
    }

    /**
     * FG-W5-05: the same change at one location. {@code locationId} null means the default location,
     * which is what every existing caller means. Writes the default location through products (the
     * trigger copies it to stock_levels) and any other location through stock_levels.
     */
    @Transactional
    public Map<String, Object> moveAt(long businessId, long productId, Long locationId, BigDecimal change, String reason,
                                      Long saleId, Long appointmentId, Long purchaseOrderId, String note) {
        if (change == null || change.signum() == 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A movement needs an amount");
        }
        Location loc = location(businessId, locationId);
        int whole = change.setScale(0, java.math.RoundingMode.CEILING).intValue();
        jdbc.update(
                "INSERT INTO stock_movements (business_id, product_id, change, reason, sale_id, appointment_id, "
                + "purchase_order_id, note, location_id) VALUES (?,?,?,?,?,?,?,?,?)",
                businessId, productId, change, reason, saleId, appointmentId, purchaseOrderId, note, loc.id());

        Integer before = loc.isDefault() ? stockOf(productId, businessId) : null;
        if (loc.isDefault()) {
            jdbc.update(
                    "UPDATE products SET quantity_on_hand = GREATEST(0, quantity_on_hand + ?), updated_at = NOW() "
                    + "WHERE id = ? AND business_id = ?", whole, productId, businessId);
        } else {
            jdbc.update(
                    "INSERT INTO stock_levels (product_id, location_id, business_id, quantity_on_hand) "
                    + "SELECT p.id, ?, p.business_id, GREATEST(0, ?) FROM products p WHERE p.id = ? AND p.business_id = ? "
                    + "ON CONFLICT (product_id, location_id) DO UPDATE "
                    + "SET quantity_on_hand = GREATEST(0, stock_levels.quantity_on_hand + ?)",
                    loc.id(), whole, productId, businessId, whole);
        }

        if (before != null && salonPush != null) {
            Integer after = stockOf(productId, businessId);
            if (after != null && after < before) alertLow(businessId, productId, before, after);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("productId", productId);
        out.put("change", change);
        out.put("reason", reason);
        out.put("locationId", loc.publicId());
        return out;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.booksy.notification.api.SalonPushApi salonPush;

    private Integer stockOf(long productId, long businessId) {
        try {
            List<Integer> r = jdbc.queryForList("SELECT quantity_on_hand FROM products WHERE id = ? AND business_id = ?", Integer.class, productId, businessId);
            return r.isEmpty() ? null : r.get(0);
        } catch (RuntimeException e) { return null; }
    }

    /** Low-stock push the moment the level is crossed. Never affects the movement. */
    private void alertLow(long businessId, long productId, int before, int after) {
        try {
            List<Map<String, Object>> p = jdbc.queryForList("SELECT name, low_stock_threshold FROM products WHERE id = ? AND business_id = ?", productId, businessId);
            if (p.isEmpty()) return;
            int th = p.get(0).get("low_stock_threshold") instanceof Number n ? n.intValue() : 0;
            salonPush.stockMoved(businessId, productId, String.valueOf(p.get(0).get("name")), before, after, th);
        } catch (RuntimeException e) { /* best effort */ }
    }

    // ----- locations (FG-W5-05) -----

    /** A location of this salon, resolved from its public id (or the default when none is given). */
    record Location(long id, boolean isDefault, String publicId) {}

    Location location(long businessId, Long locationId) {
        List<Map<String, Object>> rows = locationId == null
                ? jdbc.queryForList("SELECT id, is_default, CAST(public_id AS VARCHAR) AS public_id FROM stock_locations "
                        + "WHERE business_id = ? AND is_default", businessId)
                : jdbc.queryForList("SELECT id, is_default, CAST(public_id AS VARCHAR) AS public_id FROM stock_locations "
                        + "WHERE business_id = ? AND id = ?", businessId, locationId);
        if (rows.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No such stock location");
        }
        Map<String, Object> r = rows.get(0);
        return new Location(((Number) r.get("id")).longValue(), Boolean.TRUE.equals(r.get("is_default")),
                String.valueOf(r.get("public_id")));
    }

    public List<Map<String, Object>> locations(long businessId) {
        return jdbc.queryForList(
                "SELECT CAST(public_id AS VARCHAR) AS id, name, is_default FROM stock_locations "
                + "WHERE business_id = ? ORDER BY is_default DESC, name, id", businessId);
    }

    @Transactional
    public Map<String, Object> createLocation(long businessId, String name) {
        String clean = cleanName(name);
        jdbc.update("INSERT INTO stock_locations (business_id, name, is_default) VALUES (?,?,FALSE)", businessId, clean);
        return locations(businessId).stream().filter(l -> clean.equals(l.get("name"))).reduce((a, b) -> b).orElse(Map.of());
    }

    @Transactional
    public Map<String, Object> renameLocation(long businessId, long locationId, String name) {
        Location loc = location(businessId, locationId);
        jdbc.update("UPDATE stock_locations SET name = ? WHERE id = ? AND business_id = ?",
                cleanName(name), loc.id(), businessId);
        return locations(businessId).stream().filter(l -> loc.publicId().equals(l.get("id"))).findFirst().orElse(Map.of());
    }

    private static String cleanName(String name) {
        String n = name == null ? "" : name.trim();
        if (n.isEmpty() || n.length() > 120) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A location needs a name of up to 120 characters");
        }
        return n;
    }

    /** What a location holds of each active product, and whether that is at or under the threshold. */
    public List<Map<String, Object>> levels(long businessId, Long locationId) {
        Location loc = location(businessId, locationId);
        return jdbc.queryForList(
                "SELECT CAST(p.public_id AS VARCHAR) AS id, p.name, p.sku, COALESCE(sl.quantity_on_hand, 0) AS quantity_on_hand, "
                + "p.low_stock_threshold, (COALESCE(sl.quantity_on_hand, 0) <= p.low_stock_threshold) AS low "
                + "FROM products p LEFT JOIN stock_levels sl ON sl.product_id = p.id AND sl.location_id = ? "
                + "WHERE p.business_id = ? AND p.is_active ORDER BY p.name, p.id", loc.id(), businessId);
    }

    /**
     * Moves stock from one location to another and keeps the record. Both movements carry reason
     * TRANSFER; the transfer row is what the hub lists. Refused when the source does not hold enough.
     */
    @Transactional
    public Map<String, Object> transfer(long businessId, long productId, long fromLocationId, long toLocationId,
                                        int quantity, String note) {
        if (quantity <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A transfer needs a quantity above zero");
        }
        Location from = location(businessId, fromLocationId);
        Location to = location(businessId, toLocationId);
        if (from.id() == to.id()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Pick two different locations");
        }
        Integer owned = jdbc.queryForObject("SELECT COUNT(*) FROM products WHERE id = ? AND business_id = ?",
                Integer.class, productId, businessId);
        if (owned == null || owned == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No such product");
        }
        Integer held = jdbc.queryForObject(
                "SELECT COALESCE((SELECT quantity_on_hand FROM stock_levels WHERE product_id = ? AND location_id = ?), 0)",
                Integer.class, productId, from.id());
        if (held == null || held < quantity) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Not enough stock at the source location");
        }
        String cleanNote = note == null || note.isBlank() ? null : note.trim();
        moveAt(businessId, productId, from.id(), BigDecimal.valueOf(-quantity), "TRANSFER", null, null, null, cleanNote);
        moveAt(businessId, productId, to.id(), BigDecimal.valueOf(quantity), "TRANSFER", null, null, null, cleanNote);
        jdbc.update("INSERT INTO stock_transfers (business_id, product_id, from_location_id, to_location_id, quantity, note) "
                + "VALUES (?,?,?,?,?,?)", businessId, productId, from.id(), to.id(), quantity, cleanNote);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("productId", productId);
        out.put("fromLocationId", from.publicId());
        out.put("toLocationId", to.publicId());
        out.put("quantity", quantity);
        return out;
    }

    public List<Map<String, Object>> transfers(long businessId, int limit) {
        return jdbc.queryForList(
                "SELECT CAST(t.public_id AS VARCHAR) AS id, CAST(p.public_id AS VARCHAR) AS product_id, p.name AS product_name, "
                + "CAST(fl.public_id AS VARCHAR) AS from_location_id, fl.name AS from_name, "
                + "CAST(tl.public_id AS VARCHAR) AS to_location_id, tl.name AS to_name, t.quantity, t.note, t.created_at "
                + "FROM stock_transfers t JOIN products p ON p.id = t.product_id "
                + "JOIN stock_locations fl ON fl.id = t.from_location_id JOIN stock_locations tl ON tl.id = t.to_location_id "
                + "WHERE t.business_id = ? ORDER BY t.created_at DESC, t.id DESC LIMIT ?",
                businessId, Math.min(Math.max(limit, 1), 200));
    }

    public List<Map<String, Object>> movements(long businessId, Long productId, int limit) {
        return movements(businessId, productId, null, limit);
    }

    /** FG-W5-05: the movements of one location (the default when none is given); movements are per location. */
    public List<Map<String, Object>> movements(long businessId, Long productId, Long locationId, int limit) {
        Location loc = location(businessId, locationId);
        return jdbc.queryForList(
                "SELECT m.id, m.product_id, p.name AS product_name, m.change, m.reason, m.sale_id, "
                + "m.note, m.created_at FROM stock_movements m JOIN products p ON p.id = m.product_id "
                + "WHERE m.business_id = ? AND m.location_id = ? AND (?::bigint IS NULL OR m.product_id = ?::bigint) "
                + "ORDER BY m.created_at DESC LIMIT ?",
                businessId, loc.id(), productId, productId, Math.min(Math.max(limit, 1), 500));
    }

    /** A stocktake: what was counted becomes the truth, and the difference is a movement. */
    @Transactional
    public Map<String, Object> count(long businessId, long productId, int counted, String note) {
        return count(businessId, productId, null, counted, note);
    }

    /** FG-W5-05: a stocktake at one location (the default when none is given). */
    @Transactional
    public Map<String, Object> count(long businessId, long productId, Long locationId, int counted, String note) {
        Location loc = location(businessId, locationId);
        Integer owned = jdbc.queryForObject("SELECT COUNT(*) FROM products WHERE id = ? AND business_id = ?",
                Integer.class, productId, businessId);
        if (owned == null || owned == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No such product");
        }
        Integer onHand = jdbc.queryForObject(
                "SELECT COALESCE((SELECT quantity_on_hand FROM stock_levels WHERE product_id = ? AND location_id = ?), 0)",
                Integer.class, productId, loc.id());
        BigDecimal difference = BigDecimal.valueOf((long) counted - (onHand == null ? 0 : onHand));
        if (difference.signum() != 0) {
            moveAt(businessId, productId, loc.id(), difference, "COUNT", null, null, null, note);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("productId", productId);
        out.put("was", onHand == null ? 0 : onHand);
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
        return lowStock(businessId, null);
    }

    /** FG-W5-05: the same list for one location (the default when none is given). */
    public Map<String, Object> lowStock(long businessId, Long locationId) {
        Location loc = location(businessId, locationId);
        Map<String, Object> out = new LinkedHashMap<>();

        out.put("items", jdbc.queryForList(
                "SELECT p.id, p.name, p.sku, sl.quantity_on_hand, p.low_stock_threshold, "
                + "COALESCE(u.weekly_use, 0) AS weekly_use, "
                + "CASE WHEN COALESCE(u.weekly_use, 0) > 0 "
                + "     THEN ROUND(sl.quantity_on_hand / u.weekly_use * 7) ELSE NULL END AS days_left "
                + "FROM stock_levels sl JOIN products p ON p.id = sl.product_id LEFT JOIN ("
                + "  SELECT product_id, ABS(SUM(change)) / 4.0 AS weekly_use FROM stock_movements "
                + "  WHERE business_id = ? AND location_id = ? AND change < 0 AND created_at > NOW() - INTERVAL '28 days' "
                + "  GROUP BY product_id"
                + ") u ON u.product_id = p.id "
                + "WHERE sl.location_id = ? AND p.business_id = ? AND p.is_active "
                + "AND sl.quantity_on_hand <= p.low_stock_threshold "
                + "ORDER BY days_left NULLS LAST, sl.quantity_on_hand", businessId, loc.id(), loc.id(), businessId));

        out.put("outOfStock", jdbc.queryForObject(
                "SELECT COUNT(*) FROM stock_levels sl JOIN products p ON p.id = sl.product_id "
                + "WHERE sl.location_id = ? AND p.business_id = ? AND p.is_active AND sl.quantity_on_hand = 0",
                Integer.class, loc.id(), businessId));

        return out;
    }
}
