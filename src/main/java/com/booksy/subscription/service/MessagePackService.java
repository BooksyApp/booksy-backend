package com.booksy.subscription.service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.platform.payments.billing.BillingCustomers;
import com.booksy.platform.payments.billing.BillingProvider;
import com.booksy.platform.payments.billing.BillingProviderException;
import com.booksy.platform.pricing.SalonPriceOverrides;
import com.booksy.subscription.api.BillingPurchaseApi;

/**
 * SMS / WhatsApp prepaid packs: a one-off Checkout, and a balance credited when the payment
 * lands. Only the balance and the purchase exist; nothing consumes the balance yet because no
 * message provider is connected.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class MessagePackService implements BillingPurchaseApi {

    public static final String PAYMENT_TYPE = "message_pack";

    private final JdbcTemplate jdbc;
    private final BillingProvider provider;
    private final BillingCustomers customers;
    private final SalonPriceOverrides overrides;

    public List<Map<String, Object>> packsFor(String country) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : jdbc.queryForList(
                "SELECT * FROM message_packs WHERE country_code = ? AND active ORDER BY channel, sort_order, quantity",
                country == null ? "" : country.toUpperCase())) {
            out.add(CatalogViews.pack(r));
        }
        return out;
    }

    /** Packs on sale for this salon: price/currency are what it pays (override or default). */
    public List<Map<String, Object>> packsForSalon(long businessId, String country) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : jdbc.queryForList(
                "SELECT * FROM message_packs WHERE country_code = ? AND active ORDER BY channel, sort_order, quantity",
                country == null ? "" : country.toUpperCase())) {
            Map<String, Object> m = CatalogViews.pack(r);
            SalonPriceOverrides.Price p = packPrice(businessId, r);
            m.put("price", p.amount());
            m.put("currency", p.currency());
            m.put("overridden", p.overridden());
            m.put("defaultPrice", p.defaultAmount());
            m.put("defaultCurrency", p.defaultCurrency());
            out.add(m);
        }
        return out;
    }

    SalonPriceOverrides.Price packPrice(long businessId, Map<String, Object> packRow) {
        return overrides.effective(businessId, SalonPriceOverrides.Kind.MESSAGE_PACK,
                ((Number) packRow.get("id")).longValue(), (BigDecimal) packRow.get("price"), (String) packRow.get("currency"));
    }

    public Map<String, Object> balances(long businessId) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("WHATSAPP", 0);
        m.put("SMS", 0);
        jdbc.query("SELECT channel, balance FROM message_balances WHERE business_id = ?",
                rs -> { m.put(rs.getString("channel"), rs.getInt("balance")); }, businessId);
        return m;
    }

    public List<Map<String, Object>> purchases(long businessId) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : jdbc.queryForList(
                "SELECT public_id, channel, quantity, amount, currency, status, created_at, paid_at "
                + "FROM message_pack_purchases WHERE business_id = ? ORDER BY created_at DESC LIMIT 50", businessId)) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", String.valueOf(r.get("public_id")));
            m.put("channel", r.get("channel"));
            m.put("quantity", r.get("quantity"));
            m.put("amount", r.get("amount"));
            m.put("currency", r.get("currency"));
            m.put("status", r.get("status"));
            m.put("createdAt", String.valueOf(r.get("created_at")));
            m.put("paidAt", r.get("paid_at") == null ? null : r.get("paid_at").toString());
            out.add(m);
        }
        return out;
    }

    /** Starts a pack purchase: a PENDING row, then a one-off Checkout carrying the purchase id. */
    @Transactional
    public Map<String, Object> startPurchase(long businessId, UUID packPublicId, String successUrl, String cancelUrl) {
        List<String> country = jdbc.queryForList("SELECT country_code FROM businesses WHERE id = ?", String.class, businessId);
        if (country.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Salon not found");
        List<Map<String, Object>> packs = jdbc.queryForList(
                "SELECT * FROM message_packs WHERE public_id = ? AND active AND country_code = ?",
                packPublicId, country.get(0) == null ? "" : country.get(0));
        if (packs.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Pack not available");
        Map<String, Object> pack = packs.get(0);
        if (!provider.enabled()) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Payments are not configured");

        SalonPriceOverrides.Price effective = packPrice(businessId, pack);
        BigDecimal price = effective.amount();
        String currency = effective.currency();
        Map<String, Object> row = jdbc.queryForMap(
                "INSERT INTO message_pack_purchases (business_id, pack_id, channel, quantity, amount, currency) "
                + "VALUES (?,?,?,?,?,?) RETURNING id, public_id",
                businessId, pack.get("id"), pack.get("channel"), pack.get("quantity"), price, currency);
        long purchaseId = ((Number) row.get("id")).longValue();
        try {
            BillingProvider.CheckoutLink link = provider.createOneOffCheckout(new BillingProvider.OneOffCheckout(
                    customers.ensureCustomer(businessId), null,
                    pack.get("quantity") + " " + pack.get("channel") + " messages", price, currency,
                    com.booksy.platform.web.RedirectUrlValidator.withParam(
                            successUrl == null ? "" : successUrl, "session_id={CHECKOUT_SESSION_ID}"),
                    cancelUrl == null ? "" : cancelUrl,
                    Map.of("paymentType", PAYMENT_TYPE, "purchaseId", String.valueOf(purchaseId),
                            "businessId", String.valueOf(businessId))));
            jdbc.update("UPDATE message_pack_purchases SET provider_session_id = ? WHERE id = ?", link.sessionId(), purchaseId);
            return Map.of("checkoutUrl", link.url(), "purchaseId", String.valueOf(row.get("public_id")));
        } catch (BillingProviderException e) {
            log.error("Pack checkout failed for business {}: {}", businessId, e.getMessage());
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Billing provider error");
        }
    }

    // ----- webhook side -----

    @Override
    @Transactional
    public boolean onCheckoutCompleted(String paymentType, Map<String, String> metadata, String sessionId, String paymentRef) {
        if (!PAYMENT_TYPE.equals(paymentType)) return false;
        try {
            credit(parseId(metadata.get("purchaseId")), metadata.get("businessId"), paymentRef);
        } catch (RuntimeException e) {
            log.warn("Message pack credit failed for session {}: {}", sessionId, e.getMessage());
        }
        return true;
    }

    @Override
    @Transactional
    public boolean onCheckoutExpired(String paymentType, Map<String, String> metadata, String sessionId) {
        if (!PAYMENT_TYPE.equals(paymentType)) return false;
        Long id = parseId(metadata.get("purchaseId"));
        if (id != null) {
            jdbc.update("UPDATE message_pack_purchases SET status = 'EXPIRED' WHERE id = ? AND status = 'PENDING'", id);
        }
        return true;
    }

    /**
     * Credits the balance exactly once: the PENDING to PAID flip is a single guarded UPDATE, and
     * only the call that wins it adds the messages. A redelivered event finds the row already PAID.
     *
     * @return true when this call credited the pack
     */
    boolean credit(Long purchaseId, String businessIdFromEvent, String paymentRef) {
        if (purchaseId == null) return false;
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT business_id, channel, quantity FROM message_pack_purchases WHERE id = ?", purchaseId);
        if (rows.isEmpty()) return false;
        long businessId = ((Number) rows.get(0).get("business_id")).longValue();
        // The event names the salon too; a mismatch is a forged or mixed-up event, never credited.
        if (businessIdFromEvent != null && !businessIdFromEvent.equals(String.valueOf(businessId))) {
            log.warn("Message pack event for purchase {} names business {} but it belongs to {}",
                    purchaseId, businessIdFromEvent, businessId);
            return false;
        }
        int flipped = jdbc.update("UPDATE message_pack_purchases SET status = 'PAID', paid_at = NOW(), "
                + "provider_payment_id = COALESCE(?, provider_payment_id) WHERE id = ? AND status <> 'PAID'",
                paymentRef, purchaseId);
        if (flipped == 0) return false;
        jdbc.update("INSERT INTO message_balances (business_id, channel, balance) VALUES (?, ?, ?) "
                + "ON CONFLICT (business_id, channel) DO UPDATE SET balance = message_balances.balance + EXCLUDED.balance, "
                + "updated_at = NOW()", businessId, rows.get(0).get("channel"), rows.get(0).get("quantity"));
        log.info("Credited {} {} messages to business {}", rows.get(0).get("quantity"), rows.get(0).get("channel"), businessId);
        return true;
    }

    private static Long parseId(String s) {
        try {
            return s == null ? null : Long.parseLong(s);
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
