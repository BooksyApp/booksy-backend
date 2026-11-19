package com.booksy.subscription.service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.growth.api.PromotionApi;
import com.booksy.notification.api.PlatformMessageApi;
import com.booksy.platform.payments.billing.BillingCustomers;
import com.booksy.platform.payments.billing.BillingProvider;
import com.booksy.platform.payments.billing.BillingProviderException;
import com.booksy.platform.web.RedirectUrlValidator;

/**
 * One-off charges an admin raises against a salon (description + amount + currency, optionally
 * buying promoted placement for N days). The salon sees them as "to pay" in the hub; each payment
 * is a Checkout with the amount inline, so nothing is kept in the provider.
 *
 * <p>Every hub-side method takes the salon id from the verified path and filters on it: a charge
 * of another salon is simply not found.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class CustomChargeService {

    public static final String PAYMENT_TYPE = "custom_charge";

    private final JdbcTemplate jdbc;
    private final BillingProvider provider;
    private final BillingCustomers customers;
    private final PromotionApi promotions;
    private final PlatformMessageApi messages;
    private final RedirectUrlValidator redirectUrls;

    @Value("${app.hub-url:https://business.getbooqi.tech}")
    private String hubUrl;

    // ----- reads -----

    /** What the salon still has to pay (hub "Ödənilməli"). */
    public List<Map<String, Object>> pendingForSalon(long businessId) {
        return list(businessId, true);
    }

    /** Admin: every charge of one salon, newest first. */
    public List<Map<String, Object>> listForSalon(long businessId) {
        return list(businessId, false);
    }

    private List<Map<String, Object>> list(long businessId, boolean pendingOnly) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : jdbc.queryForList(
                "SELECT public_id, description, amount, currency, promotion_days, status, created_by, created_at, "
                + "emailed_at, paid_at FROM billing_custom_charges WHERE business_id = ? "
                + (pendingOnly ? "AND status = 'PENDING' " : "") + "ORDER BY created_at DESC LIMIT 100", businessId)) {
            out.add(view(r));
        }
        return out;
    }

    private Map<String, Object> view(Map<String, Object> r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", String.valueOf(r.get("public_id")));
        m.put("description", r.get("description"));
        m.put("amount", r.get("amount"));
        m.put("currency", r.get("currency"));
        m.put("promotionDays", r.get("promotion_days"));
        m.put("status", r.get("status"));
        m.put("createdAt", String.valueOf(r.get("created_at")));
        m.put("emailedAt", r.get("emailed_at") == null ? null : r.get("emailed_at").toString());
        m.put("paidAt", r.get("paid_at") == null ? null : r.get("paid_at").toString());
        return m;
    }

    // ----- admin writes -----

    @Transactional
    public Map<String, Object> create(long businessId, String description, BigDecimal amount, String currency,
                                      Integer promotionDays, String actor) {
        String d = description == null ? "" : description.trim();
        if (d.isEmpty() || d.length() > 200) throw bad("description is required (max 200)");
        if (amount == null || amount.signum() <= 0 || amount.compareTo(new BigDecimal("100000")) > 0)
            throw bad("amount must be greater than 0");
        if (currency == null || !currency.matches("[A-Za-z]{3}")) throw bad("currency must be an ISO code");
        if (promotionDays != null && (promotionDays < 1 || promotionDays > 365)) throw bad("promotionDays must be 1..365");
        Integer exists = jdbc.queryForObject("SELECT COUNT(*) FROM businesses WHERE id = ?", Integer.class, businessId);
        if (exists == null || exists == 0) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Salon not found");
        Map<String, Object> row = jdbc.queryForMap(
                "INSERT INTO billing_custom_charges (business_id, description, amount, currency, promotion_days, created_by) "
                + "VALUES (?,?,?,?,?,?) RETURNING public_id, description, amount, currency, promotion_days, status, "
                + "created_by, created_at, emailed_at, paid_at",
                businessId, d, amount.setScale(2, java.math.RoundingMode.HALF_UP), currency.toUpperCase(), promotionDays, actor);
        return view(row);
    }

    /** @return true when a PENDING charge was cancelled */
    @Transactional
    public boolean cancel(long businessId, UUID chargeId) {
        return jdbc.update("UPDATE billing_custom_charges SET status = 'CANCELLED' "
                + "WHERE public_id = ? AND business_id = ? AND status = 'PENDING'", chargeId, businessId) > 0;
    }

    /** Emails the salon owner a pointer to the hub billing page where the charge is paid. */
    @Transactional
    public boolean email(long businessId, UUID chargeId) {
        Map<String, Object> c = pending(businessId, chargeId);
        List<Map<String, Object>> owner = jdbc.queryForList(
                "SELECT u.email, b.name, b.country_code FROM businesses b JOIN users u ON u.id = b.owner_id WHERE b.id = ?",
                businessId);
        if (owner.isEmpty() || owner.get(0).get("email") == null) throw bad("The salon has no owner email");
        String country = String.valueOf(owner.get(0).get("country_code"));
        String lang = "AZ".equals(country) ? "az" : "RU".equals(country) ? "ru" : "en";
        String amount = c.get("amount") + " " + c.get("currency");
        String link = (hubUrl.endsWith("/") ? hubUrl : hubUrl + "/") + "billing";
        String subject;
        String body;
        switch (lang) {
            case "az" -> {
                subject = "booqi: ödəniş tələb olunur";
                body = c.get("description") + " — " + amount + ".\nÖdəniş üçün booqi panelində Billing səhifəsini açın: " + link;
            }
            case "ru" -> {
                subject = "booqi: требуется оплата";
                body = c.get("description") + " — " + amount + ".\nОплатите на странице Billing в панели booqi: " + link;
            }
            default -> {
                subject = "booqi: a payment is due";
                body = c.get("description") + " — " + amount + ".\nPay it on the Billing page of your booqi panel: " + link;
            }
        }
        int queued = messages.broadcastEmail(List.of(String.valueOf(owner.get(0).get("email"))), subject, body);
        if (queued > 0) {
            jdbc.update("UPDATE billing_custom_charges SET emailed_at = NOW() WHERE id = ?", ((Number) c.get("id")).longValue());
        }
        return queued > 0;
    }

    // ----- paying -----

    /**
     * A fresh Checkout for one pending charge of this salon, amount inline. Called by the salon
     * (hub "Pay") and by admin ("payment link"); the second argument is always the salon whose
     * path/tenant was verified.
     */
    @Transactional
    public Map<String, Object> startPayment(long businessId, UUID chargeId, String successUrl, String cancelUrl) {
        Map<String, Object> c = pending(businessId, chargeId);
        if (!provider.enabled()) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Payments are not configured");
        try {
            BillingProvider.CheckoutLink link = provider.createOneOffCheckout(new BillingProvider.OneOffCheckout(
                    customers.ensureCustomer(businessId), null, (String) c.get("description"),
                    (BigDecimal) c.get("amount"), (String) c.get("currency"),
                    RedirectUrlValidator.withParam(redirectUrls.sanitizeForHub(successUrl), "session_id={CHECKOUT_SESSION_ID}"),
                    redirectUrls.sanitizeForHub(cancelUrl),
                    Map.of("paymentType", PAYMENT_TYPE, "chargeId", String.valueOf(((Number) c.get("id")).longValue()),
                            "businessId", String.valueOf(businessId))));
            jdbc.update("UPDATE billing_custom_charges SET provider_session_id = ? WHERE id = ?",
                    link.sessionId(), ((Number) c.get("id")).longValue());
            return Map.of("checkoutUrl", link.url());
        } catch (BillingProviderException e) {
            log.error("Custom charge checkout failed for business {}: {}", businessId, e.getMessage());
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Billing provider error");
        }
    }

    private Map<String, Object> pending(long businessId, UUID chargeId) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT id, description, amount, currency FROM billing_custom_charges "
                + "WHERE public_id = ? AND business_id = ? AND status = 'PENDING'", chargeId, businessId);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No such charge waiting for payment");
        return rows.get(0);
    }

    // ----- webhook side -----

    /**
     * Marks the charge paid exactly once: the PENDING to PAID flip is one guarded UPDATE and only
     * the call that wins it starts the placement (if the charge buys any). A redelivery or a second
     * event finds it PAID and does nothing. A cancelled charge that was paid anyway is still marked
     * paid (the money is real) and logged for ops.
     *
     * @return true when the payment type is ours (handled or already handled)
     */
    @Transactional
    public boolean onCheckoutCompleted(String paymentType, Map<String, String> metadata, String sessionId, String paymentRef) {
        if (!PAYMENT_TYPE.equals(paymentType)) return false;
        Long id = parse(metadata.get("chargeId"));
        if (id == null) return true;
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT business_id, amount, currency, promotion_days FROM billing_custom_charges WHERE id = ?", id);
        if (rows.isEmpty()) return true;
        long businessId = ((Number) rows.get(0).get("business_id")).longValue();
        // The event names the salon too; a mismatch is a forged or mixed-up event, never applied.
        String fromEvent = metadata.get("businessId");
        if (fromEvent != null && !fromEvent.equals(String.valueOf(businessId))) {
            log.warn("Custom charge event for charge {} names business {} but it belongs to {}", id, fromEvent, businessId);
            return true;
        }
        int flipped = jdbc.update("UPDATE billing_custom_charges SET status = 'PAID', paid_at = NOW(), "
                + "provider_payment_id = COALESCE(?, provider_payment_id) WHERE id = ? AND status <> 'PAID'",
                paymentRef, id);
        if (flipped == 0) return true;
        Object days = rows.get(0).get("promotion_days");
        if (days != null) {
            try {
                promotions.startPaidCustomPromotion(businessId, ((Number) days).intValue(),
                        (BigDecimal) rows.get(0).get("amount"), (String) rows.get(0).get("currency"), paymentRef);
            } catch (RuntimeException e) {
                log.warn("Custom charge {} paid but promotion did not start: {}", id, e.getMessage());
            }
        }
        log.info("Custom charge {} of business {} paid", id, businessId);
        return true;
    }

    private static Long parse(String s) {
        try {
            return s == null ? null : Long.parseLong(s);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static ResponseStatusException bad(String m) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, m);
    }
}
