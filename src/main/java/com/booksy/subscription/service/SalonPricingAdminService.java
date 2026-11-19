package com.booksy.subscription.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.platform.payments.billing.BillingProvider;
import com.booksy.platform.payments.billing.BillingProviderException;
import com.booksy.platform.payments.billing.TestProviderFx;
import com.booksy.platform.pricing.SalonPriceOverrides;
import com.booksy.platform.pricing.SalonPriceOverrides.Kind;

/**
 * Admin side of per-salon pricing: what a salon pays for its plan, promotion packages and message
 * packs (country default or its own override), and setting/clearing an override. Prices exist only
 * here; the payment provider is handed the amount at checkout.
 */
@Service
@RequiredArgsConstructor
public class SalonPricingAdminService {

    private final JdbcTemplate jdbc;
    private final SalonPriceOverrides overrides;
    private final BillingPlanService plans;
    private final SubscriptionService subscriptions;
    private final BillingProvider provider;
    private final TestProviderFx fx;

    /** The whole Billing-tab price table for one salon. */
    public Map<String, Object> pricing(long businessId) {
        Map<String, Object> biz = business(businessId);
        String country = (String) biz.get("country_code");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("country", country);
        out.put("fxRate", fx.aznToEur());
        out.put("fxNote", "AZN to EUR conversion applies to the Stripe test provider only; records stay in AZN.");
        out.put("providerId", provider.id());

        Long currentPlanId = jdbc.queryForList("SELECT plan_id FROM business_subscriptions WHERE business_id = ?", Long.class,
                businessId).stream().findFirst().orElse(null);
        List<Map<String, Object>> planRows = new ArrayList<>();
        for (Map<String, Object> r : jdbc.queryForList(
                "SELECT * FROM billing_plans WHERE country_code = ? AND active ORDER BY sort_order, id", country)) {
            Map<String, Object> m = row(r, "id", name(r), businessId, Kind.PLAN,
                    (BigDecimal) r.get("monthly_price"), (String) r.get("currency"));
            m.put("planKey", r.get("plan_key"));
            m.put("current", currentPlanId != null && currentPlanId == ((Number) r.get("id")).longValue());
            planRows.add(m);
        }
        out.put("plans", planRows);

        List<Map<String, Object>> promo = new ArrayList<>();
        for (Map<String, Object> r : jdbc.queryForList(
                "SELECT * FROM promotion_packages WHERE country_code = ? AND active ORDER BY sort_order, days", country)) {
            Map<String, Object> m = row(r, "id", name(r), businessId, Kind.PROMO_PACKAGE,
                    (BigDecimal) r.get("price"), (String) r.get("currency"));
            m.put("days", r.get("days"));
            promo.add(m);
        }
        out.put("promotionPackages", promo);

        List<Map<String, Object>> packs = new ArrayList<>();
        for (Map<String, Object> r : jdbc.queryForList(
                "SELECT * FROM message_packs WHERE country_code = ? AND active ORDER BY channel, sort_order, quantity", country)) {
            Map<String, Object> m = row(r, "id", name(r), businessId, Kind.MESSAGE_PACK,
                    (BigDecimal) r.get("price"), (String) r.get("currency"));
            m.put("channel", r.get("channel"));
            m.put("quantity", r.get("quantity"));
            packs.add(m);
        }
        out.put("messagePacks", packs);
        return out;
    }

    private Map<String, Object> row(Map<String, Object> r, String idCol, String name, long businessId, Kind kind,
                                    BigDecimal defAmount, String defCurrency) {
        SalonPriceOverrides.Price eff = overrides.effective(businessId, kind, ((Number) r.get(idCol)).longValue(),
                defAmount, defCurrency);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", String.valueOf(r.get("public_id")));
        m.put("name", name);
        m.put("defaultAmount", defAmount);
        m.put("defaultCurrency", defCurrency);
        m.put("overridden", eff.overridden());
        m.put("amount", eff.amount());
        m.put("currency", eff.currency());
        m.put("charge", chargeView(eff.amount(), eff.currency()));
        return m;
    }

    /** What the provider will really be asked to bill, so admin sees both figures (test conversion). */
    private Map<String, Object> chargeView(BigDecimal amount, String currency) {
        Map<String, Object> m = new LinkedHashMap<>();
        try {
            BillingProvider.ChargeAmount c = provider.chargeAmount(amount, currency);
            m.put("amount", c.amount());
            m.put("currency", c.currency());
            m.put("converted", c.converted());
            m.put("rate", c.rate());
        } catch (BillingProviderException e) {
            m.put("error", e.getMessage());
        }
        return m;
    }

    /**
     * Sets (or, with a null amount, clears) the salon's price and returns an audit detail string
     * "kind ref: old -> new". For a PLAN that the salon is subscribed to, the live subscription is
     * re-priced per {@code applyNow}.
     */
    @Transactional
    public Map<String, Object> setOverride(long businessId, Kind kind, UUID ref, BigDecimal amount, String currency,
                                           boolean applyNow, String actor) {
        Map<String, Object> biz = business(businessId);
        Map<String, Object> target = catalogueRow(kind, ref, (String) biz.get("country_code"));
        long refId = ((Number) target.get("id")).longValue();
        BigDecimal defAmount = (BigDecimal) target.get(kind == Kind.PLAN ? "monthly_price" : "price");
        String defCurrency = (String) target.get("currency");
        SalonPriceOverrides.Price before = overrides.effective(businessId, kind, refId, defAmount, defCurrency);

        String detail;
        if (amount == null) {
            overrides.clear(businessId, kind, refId);
            detail = kind + " " + ref + ": " + fmt(before) + " -> default " + defAmount.toPlainString() + " " + defCurrency;
        } else {
            if (amount.signum() < 0 || amount.compareTo(new BigDecimal("100000")) > 0)
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "amount must be 0..100000");
            if (kind != Kind.PLAN && amount.signum() == 0)
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "amount must be greater than 0");
            String cur = currency == null || currency.isBlank() ? defCurrency : currency.toUpperCase();
            if (!cur.matches("[A-Z]{3}")) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "currency must be an ISO code");
            overrides.set(businessId, kind, refId, amount.setScale(2, RoundingMode.HALF_UP), cur, actor);
            detail = kind + " " + ref + ": " + fmt(before) + " -> " + amount.setScale(2, RoundingMode.HALF_UP).toPlainString() + " " + cur;
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("detail", detail);
        String subscription = "NOT_APPLICABLE";
        if (kind == Kind.PLAN) {
            subscription = subscriptions.reapplyPrice(businessId, refId, applyNow);
            out.put("detail", detail + " (" + subscription + ")");
        }
        out.put("subscription", subscription);
        return out;
    }

    private static String fmt(SalonPriceOverrides.Price p) {
        return p.amount().toPlainString() + " " + p.currency() + (p.overridden() ? " (override)" : " (default)");
    }

    private Map<String, Object> catalogueRow(Kind kind, UUID ref, String country) {
        String table = switch (kind) {
            case PLAN -> "billing_plans";
            case PROMO_PACKAGE -> "promotion_packages";
            case MESSAGE_PACK -> "message_packs";
        };
        // A catalogue row of another country is not this salon's to price.
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT * FROM " + table + " WHERE public_id = ? AND country_code = ?", ref, country);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Not in this salon's country list");
        return rows.get(0);
    }

    private Map<String, Object> business(long businessId) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT country_code, currency FROM businesses WHERE id = ?", businessId);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Salon not found");
        return rows.get(0);
    }

    private static String name(Map<String, Object> r) {
        return String.valueOf(r.get("name_en") != null ? r.get("name_en") : r.get("name_az"));
    }
}
