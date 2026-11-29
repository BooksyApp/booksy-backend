package com.booksy.booking.service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import com.fasterxml.jackson.databind.JsonNode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.catalog.api.ProductApi;
import com.booksy.notification.api.PlatformMessageApi;
import com.booksy.platform.web.RedirectUrlValidator;

/**
 * FG-W6-09: the online shop, "order and pick up". Prices, totals and availability are all worked out
 * here from the product rows; the customer sends only product ids and quantities.
 *
 * <p>Life of an order: PENDING_PAYMENT, then PAID (the verified webhook), READY (the salon), PICKED_UP
 * (the salon); or CANCELLED with a refund. Stock is <em>reserved</em> while an order is paid, ready or
 * waiting for payment (never sold twice) and only <em>deducted</em>, at the default stock location,
 * when it is picked up. Wallet credit used on the order is taken when it is made and returned if the
 * order expires or is cancelled.
 */
@Service
@Slf4j
public class ShopOrderService {

    /** How long an unpaid order holds its stock: the Stripe session lives 30 minutes, plus slack. */
    static final int HOLD_MINUTES = 45;
    static final int MAX_LINES = 20;
    static final int MAX_QTY = 20;
    private static final BigDecimal STRIPE_MIN = new BigDecimal("0.50");
    private static final Set<String> LOCALES = Set.of("az", "en", "ru");

    private static final String RESERVED_SQL =
            "SELECT COALESCE(SUM(i.quantity), 0) FROM shop_order_items i JOIN shop_orders o ON o.id = i.order_id "
            + "WHERE i.product_id = ? AND (o.status IN ('PAID', 'READY') OR (o.status = 'PENDING_PAYMENT' "
            + "AND o.created_at > NOW() - (? * INTERVAL '1 minute')))";

    public record Line(String productId, int quantity) {}

    public record Checkout(List<Line> items, boolean useWallet, String locale, String successUrl, String cancelUrl) {}

    private final JdbcTemplate jdbc;
    private final PaymentService payments;
    private final ClientBalanceService balances;
    private final ClientService clients;
    private final RedirectUrlValidator redirects;
    private final ProductApi products;
    private final PlatformMessageApi messages;


    private com.booksy.payment.api.SettlementApi settlementApi;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setSettlementApi(com.booksy.payment.api.SettlementApi settlementApi) {
        this.settlementApi = settlementApi;
    }

    public ShopOrderService(JdbcTemplate jdbc, PaymentService payments, ClientBalanceService balances,
                            ClientService clients, RedirectUrlValidator redirects, ProductApi products,
                            PlatformMessageApi messages) {
        this.jdbc = jdbc;
        this.payments = payments;
        this.balances = balances;
        this.clients = clients;
        this.redirects = redirects;
        this.products = products;
        this.messages = messages;
    }

    // ---------------------------------------------------------------- customer side

    /** Public: what the salon page shows. Only products marked "sell online" that have stock left. */
    public List<Map<String, Object>> catalog(long businessId) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT p.id, CAST(p.public_id AS VARCHAR) AS public_id, p.name, p.price, p.quantity_on_hand "
                + "FROM products p WHERE p.business_id = ? AND p.is_active AND p.sell_online AND p.price > 0 "
                + "ORDER BY p.name, p.id", businessId);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            int available = ((Number) r.get("quantity_on_hand")).intValue() - reserved(((Number) r.get("id")).longValue());
            if (available <= 0) continue;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", r.get("public_id"));
            m.put("name", r.get("name"));
            m.put("price", r.get("price"));
            m.put("available", Math.min(available, MAX_QTY));
            out.add(m);
        }
        return out;
    }

    /** Makes the order, reserves its stock and either opens Checkout or, when the wallet covers it all, pays it. */
    @Transactional
    public Map<String, Object> startCheckout(String email, long businessId, Checkout req) {
        payments.requireOnlinePaymentsLive();
        if (!payments.isOnlineEnabled()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Online payments are not switched on");
        }
        if (req == null || req.items() == null || req.items().isEmpty() || req.items().size() > MAX_LINES) {
            throw bad("The cart needs between 1 and " + MAX_LINES + " items");
        }
        Map<UUID, Integer> wanted = new LinkedHashMap<>();
        for (Line l : req.items()) {
            UUID id = WalletService.parse(l.productId());
            if (id == null || l.quantity() < 1 || l.quantity() > MAX_QTY || wanted.putIfAbsent(id, l.quantity()) != null) {
                throw bad("Each product may appear once, with a quantity from 1 to " + MAX_QTY);
            }
        }
        // Locked in id order so two carts for the same product queue up instead of both seeing the last one.
        List<Map<String, Object>> found = jdbc.queryForList(
                "SELECT id, CAST(public_id AS VARCHAR) AS public_id, name, price, quantity_on_hand FROM products "
                + "WHERE business_id = ? AND is_active AND sell_online AND price > 0 AND public_id IN ("
                + String.join(",", java.util.Collections.nCopies(wanted.size(), "CAST(? AS UUID)"))
                + ") ORDER BY id FOR UPDATE",
                concat(businessId, wanted.keySet().stream().map(UUID::toString).toArray()));
        if (found.size() != wanted.size()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "One of these products is no longer sold online");
        }
        BigDecimal total = BigDecimal.ZERO;
        List<Object[]> itemRows = new ArrayList<>();
        for (Map<String, Object> p : found) {
            int qty = wanted.get(UUID.fromString((String) p.get("public_id")));
            long productId = ((Number) p.get("id")).longValue();
            int available = ((Number) p.get("quantity_on_hand")).intValue() - reserved(productId);
            if (qty > available) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "Only " + Math.max(0, available) + " left of " + p.get("name"));
            }
            BigDecimal unit = ((BigDecimal) p.get("price")).setScale(2);
            total = total.add(unit.multiply(BigDecimal.valueOf(qty)));
            itemRows.add(new Object[] {productId, p.get("name"), unit, qty});
        }
        String currency = jdbc.queryForObject("SELECT currency FROM businesses WHERE id = ?", String.class, businessId);
        currency = currency == null || currency.isBlank() ? "USD" : currency.toUpperCase();

        Long clientId = clients.resolveOrCreate(businessId, nameOf(email), email, null);
        BigDecimal wallet = BigDecimal.ZERO.setScale(2);
        if (req.useWallet() && clientId != null) {
            balances.lockClient(businessId, clientId);
            wallet = balances.credit(clientId).min(total);
            // Stripe will not take less than 0.50: leave that much for the card rather than fail.
            BigDecimal rest = total.subtract(wallet);
            if (rest.signum() > 0 && rest.compareTo(STRIPE_MIN) < 0) wallet = total.subtract(STRIPE_MIN).max(BigDecimal.ZERO);
        }
        BigDecimal card = total.subtract(wallet);
        String locale = req.locale() == null ? null : req.locale().trim().toLowerCase();
        if (locale != null && !LOCALES.contains(locale)) locale = null;

        Map<String, Object> order = jdbc.queryForMap(
                "INSERT INTO shop_orders (business_id, client_id, buyer_email, buyer_name, locale, total, wallet_amount, "
                + "card_amount, currency, status, paid_at) VALUES (?,?,?,?,?,?,?,?,?,?,?) RETURNING id, public_id",
                businessId, clientId, email, nameOf(email), locale, total, wallet, card, currency,
                card.signum() == 0 ? "PAID" : "PENDING_PAYMENT",
                card.signum() == 0 ? new java.sql.Timestamp(System.currentTimeMillis()) : null);
        long orderId = ((Number) order.get("id")).longValue();
        UUID publicId = (UUID) order.get("public_id");
        for (Object[] r : itemRows) {
            jdbc.update("INSERT INTO shop_order_items (order_id, product_id, name, unit_price, quantity) VALUES (?,?,?,?,?)",
                    orderId, r[0], r[1], r[2], r[3]);
        }
        if (wallet.signum() > 0) {
            balances.spendCredit(businessId, clientId, wallet, null, orderId);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("orderId", publicId.toString());
        out.put("total", total);
        out.put("walletAmount", wallet);
        out.put("cardAmount", card);
        out.put("currency", currency);
        if (card.signum() == 0) {
            out.put("status", "PAID");
            out.put("checkoutUrl", null);
            notifyPaid(orderId);
            return out;
        }
        String salon = jdbc.queryForObject("SELECT name FROM businesses WHERE id = ?", String.class, businessId);
        out.put("status", "PENDING_PAYMENT");
        out.put("checkoutUrl", payments.createPurchaseSession("Shop order - " + salon, card, currency,
                redirects.sanitize(req.successUrl()), redirects.sanitize(req.cancelUrl()), email,
                Map.of("paymentType", "shop_order", "shopOrderId", publicId.toString(),
                        "businessId", String.valueOf(businessId)), 30));
        return out;
    }

    /** The signed-in customer's own orders, newest first. */
    public List<Map<String, Object>> myOrders(String email) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT o.id AS oid, CAST(o.public_id AS VARCHAR) AS id, o.business_id, b.name AS salon_name, o.status, "
                + "o.total, o.currency, o.created_at, o.paid_at, o.ready_at, o.picked_up_at FROM shop_orders o "
                + "JOIN businesses b ON b.id = o.business_id WHERE LOWER(o.buyer_email) = LOWER(?) "
                + "ORDER BY o.created_at DESC LIMIT 50", email);
        for (Map<String, Object> r : rows) {
            long oid = ((Number) r.remove("oid")).longValue();
            r.put("ref", refOf((String) r.get("id")));
            r.put("items", items(oid));
        }
        return rows;
    }

    // ---------------------------------------------------------------- webhook

    /**
     * Checkout was paid. The PENDING_PAYMENT to PAID flip is the idempotency gate: a redelivered event
     * changes nothing and emails nothing. If the order had already expired (the customer paid after the
     * session was closed and the stock released) the card is refunded rather than the order revived.
     */
    @Transactional
    public void onPaid(JsonNode object) {
        UUID publicId = WalletService.parse(object.path("metadata").path("shopOrderId").asText(""));
        if (publicId == null) {
            log.warn("Stripe shop event carried no usable order id");
            return;
        }
        String intent = object.path("payment_intent").asText(null);
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT id, status, card_amount FROM shop_orders WHERE public_id = ? FOR UPDATE", publicId);
        if (rows.isEmpty()) {
            log.warn("Stripe shop event for unknown order {}", publicId);
            return;
        }
        Map<String, Object> o = rows.get(0);
        long orderId = ((Number) o.get("id")).longValue();
        BigDecimal card = (BigDecimal) o.get("card_amount");
        String status = String.valueOf(o.get("status"));
        if ("EXPIRED".equals(status)) {
            String refund = payments.refund(intent, card, "shop order paid after it expired", "shop-late-" + publicId);
            jdbc.update("UPDATE shop_orders SET status = 'CANCELLED', cancelled_at = NOW(), stripe_payment_intent = ?, "
                    + "stripe_refund_id = ? WHERE id = ?", intent, refund, orderId);
            log.warn("Shop order {} was paid after it expired - refunded {}", publicId, refund);
            return;
        }
        if (!"PENDING_PAYMENT".equals(status)) {
            log.info("Shop order {} already settled ({})", publicId, status);
            return;
        }
        if (object.hasNonNull("amount_total") && object.path("amount_total").asLong() != PaymentService.toCents(card)) {
            log.error("Shop order {} was paid {} cents, expected {} - left unpaid", publicId,
                    object.path("amount_total").asLong(), PaymentService.toCents(card));
            return;
        }
        jdbc.update("UPDATE shop_orders SET status = 'PAID', paid_at = NOW(), stripe_payment_intent = COALESCE(?, stripe_payment_intent) "
                + "WHERE id = ? AND status = 'PENDING_PAYMENT'", intent, orderId);
        // Only the card part went to booqi (a wallet part is the salon's own client credit): booqi owes it
        // to the salon minus commission. Idempotent on the order.
        if (settlementApi != null) {
            Long business = jdbc.queryForObject("SELECT business_id FROM shop_orders WHERE id = ?", Long.class, orderId);
            settlementApi.recordOnlinePayment(business, null, intent, "shop:" + publicId, card);
        }
        notifyPaid(orderId);
    }

    /** The session ran out unpaid: release the stock and give back any wallet credit. Idempotent. */
    @Transactional
    public void onExpired(JsonNode object) {
        UUID publicId = WalletService.parse(object.path("metadata").path("shopOrderId").asText(""));
        if (publicId != null) expire(publicId);
    }

    /** Orders left unpaid past the hold are expired by the sweeper; the reservation already lapsed on its own. */
    @Transactional
    public int expireStale() {
        List<String> stale = jdbc.queryForList(
                "SELECT CAST(public_id AS VARCHAR) FROM shop_orders WHERE status = 'PENDING_PAYMENT' "
                + "AND created_at < NOW() - (? * INTERVAL '1 minute')", String.class, HOLD_MINUTES);
        for (String id : stale) expire(UUID.fromString(id));
        return stale.size();
    }

    private void expire(UUID publicId) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "UPDATE shop_orders SET status = 'EXPIRED' WHERE public_id = ? AND status = 'PENDING_PAYMENT' "
                + "RETURNING id, business_id, client_id, wallet_amount", publicId);
        if (rows.isEmpty()) return;
        Map<String, Object> o = rows.get(0);
        BigDecimal wallet = (BigDecimal) o.get("wallet_amount");
        if (wallet.signum() > 0 && o.get("client_id") != null) {
            balances.returnCredit(((Number) o.get("business_id")).longValue(), ((Number) o.get("client_id")).longValue(),
                    wallet, ((Number) o.get("id")).longValue());
        }
    }

    // ---------------------------------------------------------------- salon (hub) side

    /** Hub: products with their online switch and what is on hand, reserved and free. */
    public List<Map<String, Object>> hubProducts(long businessId) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT id, CAST(public_id AS VARCHAR) AS public_id, name, price, quantity_on_hand, sell_online "
                + "FROM products WHERE business_id = ? AND is_active ORDER BY name, id", businessId);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            int onHand = ((Number) r.get("quantity_on_hand")).intValue();
            int reserved = reserved(((Number) r.get("id")).longValue());
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", r.get("public_id"));
            m.put("name", r.get("name"));
            m.put("price", r.get("price"));
            m.put("quantityOnHand", onHand);
            m.put("reserved", reserved);
            m.put("sellOnline", Boolean.TRUE.equals(r.get("sell_online")));
            out.add(m);
        }
        return out;
    }

    @Transactional
    public void setSellOnline(long businessId, long productId, boolean on) {
        int n = jdbc.update("UPDATE products SET sell_online = ? WHERE id = ? AND business_id = ?", on, productId, businessId);
        if (n == 0) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Product not found");
    }

    public List<Map<String, Object>> hubOrders(long businessId, String status) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT id AS oid, CAST(public_id AS VARCHAR) AS id, buyer_email, buyer_name, status, total, wallet_amount, "
                + "card_amount, currency, created_at, paid_at, ready_at, picked_up_at, cancelled_at FROM shop_orders "
                + "WHERE business_id = ? AND status <> 'PENDING_PAYMENT' AND (?::text IS NULL OR status = ?) "
                + "ORDER BY created_at DESC LIMIT 200", businessId, status, status);
        for (Map<String, Object> r : rows) {
            long oid = ((Number) r.remove("oid")).longValue();
            r.put("ref", refOf((String) r.get("id")));
            r.put("items", items(oid));
        }
        return rows;
    }

    @Transactional
    public Map<String, Object> markReady(long businessId, UUID orderId) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "UPDATE shop_orders SET status = 'READY', ready_at = NOW() WHERE public_id = ? AND business_id = ? "
                + "AND status = 'PAID' RETURNING id", orderId, businessId);
        if (rows.isEmpty()) throw notInState(businessId, orderId, "paid");
        long id = ((Number) rows.get(0).get("id")).longValue();
        Map<String, Object> o = jdbc.queryForMap(
                "SELECT buyer_email, locale, business_id FROM shop_orders WHERE id = ?", id);
        messages.sendShopOrderReady((String) o.get("buyer_email"), businessId, salonName(businessId),
                refOf(orderId.toString()), (String) o.get("locale"));
        return Map.of("status", "READY");
    }

    /** Hands the order over: stock leaves the default location now, not when it was paid. */
    @Transactional
    public Map<String, Object> markPickedUp(long businessId, UUID orderId) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "UPDATE shop_orders SET status = 'PICKED_UP', picked_up_at = NOW() WHERE public_id = ? AND business_id = ? "
                + "AND status IN ('PAID', 'READY') RETURNING id", orderId, businessId);
        if (rows.isEmpty()) throw notInState(businessId, orderId, "paid or ready");
        long id = ((Number) rows.get(0).get("id")).longValue();
        for (Map<String, Object> i : jdbc.queryForList(
                "SELECT product_id, quantity FROM shop_order_items WHERE order_id = ?", id)) {
            products.deductForPickup(businessId, ((Number) i.get("product_id")).longValue(),
                    ((Number) i.get("quantity")).intValue(), "Online order " + refOf(orderId.toString()));
        }
        return Map.of("status", "PICKED_UP");
    }

    /**
     * Cancels a paid or ready order: the card part goes back through the Stripe Refund API (idempotent per
     * order), the wallet part goes back to the wallet, and the reservation ends with the status.
     */
    @Transactional
    public Map<String, Object> cancel(long businessId, UUID orderId) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "UPDATE shop_orders SET status = 'CANCELLED', cancelled_at = NOW() WHERE public_id = ? AND business_id = ? "
                + "AND status IN ('PAID', 'READY') RETURNING id, client_id, wallet_amount, card_amount, stripe_payment_intent",
                orderId, businessId);
        if (rows.isEmpty()) throw notInState(businessId, orderId, "paid or ready");
        Map<String, Object> o = rows.get(0);
        long id = ((Number) o.get("id")).longValue();
        BigDecimal card = (BigDecimal) o.get("card_amount");
        BigDecimal wallet = (BigDecimal) o.get("wallet_amount");
        String refundId = null;
        if (card.signum() > 0) {
            // A Stripe failure throws, which rolls the status back: the order is never cancelled without its refund.
            refundId = payments.refund((String) o.get("stripe_payment_intent"), card, "shop order cancelled",
                    "shop-cancel-" + orderId);
            jdbc.update("UPDATE shop_orders SET stripe_refund_id = ? WHERE id = ?", refundId, id);
        }
        if (wallet.signum() > 0 && o.get("client_id") != null) {
            balances.returnCredit(businessId, ((Number) o.get("client_id")).longValue(), wallet, id);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", "CANCELLED");
        out.put("refundedToCard", card);
        out.put("returnedToWallet", wallet);
        return out;
    }

    // ---------------------------------------------------------------- helpers

    private void notifyPaid(long orderId) {
        Map<String, Object> o = jdbc.queryForMap(
                "SELECT CAST(public_id AS VARCHAR) AS public_id, business_id, buyer_email, locale, total, currency "
                + "FROM shop_orders WHERE id = ?", orderId);
        long businessId = ((Number) o.get("business_id")).longValue();
        List<String> lines = new ArrayList<>();
        for (Map<String, Object> i : items(orderId)) {
            lines.add(i.get("quantity") + " x " + i.get("name"));
        }
        messages.sendShopOrderPaid((String) o.get("buyer_email"), businessId, salonName(businessId),
                refOf((String) o.get("public_id")), lines, (BigDecimal) o.get("total"), (String) o.get("currency"),
                (String) o.get("locale"));
    }

    private List<Map<String, Object>> items(long orderId) {
        return jdbc.queryForList("SELECT name, unit_price, quantity FROM shop_order_items WHERE order_id = ? ORDER BY id",
                orderId);
    }

    int reserved(long productId) {
        Integer n = jdbc.queryForObject(RESERVED_SQL, Integer.class, productId, HOLD_MINUTES);
        return n == null ? 0 : n;
    }

    private String salonName(long businessId) {
        return jdbc.queryForObject("SELECT name FROM businesses WHERE id = ?", String.class, businessId);
    }

    private String nameOf(String email) {
        List<String> n = jdbc.queryForList("SELECT NULLIF(TRIM(COALESCE(first_name,'') || ' ' || COALESCE(last_name,'')), '') "
                + "FROM users WHERE LOWER(email) = LOWER(?) LIMIT 1", String.class, email);
        return n.isEmpty() ? null : n.get(0);
    }

    static String refOf(String publicId) {
        return publicId == null ? "" : publicId.substring(0, Math.min(8, publicId.length())).toUpperCase();
    }

    private static Object[] concat(long first, Object[] rest) {
        Object[] all = new Object[rest.length + 1];
        all[0] = first;
        System.arraycopy(rest, 0, all, 1, rest.length);
        return all;
    }

    private static ResponseStatusException notInState(long businessId, UUID orderId, String expected) {
        return new ResponseStatusException(HttpStatus.CONFLICT, "Order " + refOf(orderId.toString())
                + " is not " + expected + " (or is not this salon's)");
    }

    private static ResponseStatusException bad(String m) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, m);
    }
}
