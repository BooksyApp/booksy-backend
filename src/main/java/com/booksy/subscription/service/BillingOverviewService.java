package com.booksy.subscription.service;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import com.booksy.platform.payments.billing.BillingProvider;
import com.booksy.platform.pricing.PricingService;

/** The hub's billing page in one read, and the admin's per-salon billing list and totals. */
@Service
@RequiredArgsConstructor
public class BillingOverviewService {

    private final JdbcTemplate jdbc;
    private final BillingProvider provider;
    private final SubscriptionService subscriptions;
    private final BillingPlanService plans;
    private final MessagePackService packs;
    private final CustomChargeService customCharges;
    private final PricingService pricing;

    /** Everything the hub billing page needs; scoped to one salon by the caller's tenant check. */
    public Map<String, Object> hubOverview(long businessId) {
        Map<String, Object> biz = jdbc.queryForMap("SELECT country_code, currency FROM businesses WHERE id = ?", businessId);
        String country = (String) biz.get("country_code");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("providerEnabled", provider.enabled());
        out.put("country", country);
        out.put("graceDays", subscriptions.graceDays());
        Map<String, Object> sub = subscriptions.subscriptionView(businessId);
        out.put("subscription", sub);

        Map<String, Object> currentPlan = null;
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT p.* FROM business_subscriptions s JOIN billing_plans p ON p.id = s.plan_id WHERE s.business_id = ?",
                businessId);
        if (!rows.isEmpty()) currentPlan = plans.viewForSalon(rows.get(0), businessId);
        out.put("plan", currentPlan);
        out.put("plans", plans.activeForSalon(businessId, country));
        out.put("nextInvoice", nextInvoice(businessId, sub, currentPlan));
        out.put("pendingCharges", customCharges.pendingForSalon(businessId));
        out.put("messageBalances", packs.balances(businessId));
        out.put("commissionPct", pricing.commissionPct(country));
        return out;
    }

    private Map<String, Object> nextInvoice(long businessId, Map<String, Object> sub, Map<String, Object> plan) {
        String status = String.valueOf(sub.get("status"));
        if (plan == null || !List.of("ACTIVE", "TRIALING", "PAST_DUE").contains(status)) return null;
        if (Boolean.TRUE.equals(sub.get("cancelAtPeriodEnd"))) return null;
        BigDecimal price = (BigDecimal) plan.get("monthlyPrice");   // effective: override or default
        if (price.signum() == 0) return null;
        Object date = "TRIALING".equals(status) && sub.get("trialEnd") != null ? sub.get("trialEnd") : sub.get("currentPeriodEnd");
        if (date == null) return null;
        // Commission lines already added as invoice items since the last invoice ride on this one.
        BigDecimal commission = jdbc.queryForObject(
                "SELECT COALESCE(SUM(c.commission_amount), 0) FROM commission_statements c "
                + "WHERE c.business_id = ? AND c.invoice_mode = 'ITEM' AND c.status = 'INVOICED' AND c.currency = ? "
                + "AND c.invoiced_at > ?::timestamp - interval '1 month'",
                BigDecimal.class, businessId, plan.get("currency"), String.valueOf(date));
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("date", date);
        m.put("planAmount", price);
        m.put("commissionAmount", commission);
        m.put("total", price.add(commission));
        m.put("currency", plan.get("currency"));
        m.put("estimate", true);
        return m;
    }

    // ----- admin -----

    /** Salons with their plan, status, MRR and overdue amount. */
    public List<Map<String, Object>> adminSalons(String country, String status, String q, int limit) {
        List<Object> args = new ArrayList<>();
        StringBuilder sql = new StringBuilder(
                "SELECT b.public_id, b.name, b.country_code, s.status, s.plan_key, s.cancel_at_period_end, "
                + "s.current_period_end, s.grace_until, COALESCE(o.amount, p.monthly_price) AS monthly_price, "
                + "COALESCE(o.currency, p.currency) AS plan_currency, o.amount IS NOT NULL AS price_overridden, p.name_en, p.name_az, "
                + "COALESCE((SELECT SUM(i.amount_due) FROM billing_invoices i WHERE i.business_id = b.id "
                + "  AND i.status = 'OPEN' AND i.attempt_count > 0), 0) AS overdue, "
                + "(SELECT i.currency FROM billing_invoices i WHERE i.business_id = b.id AND i.status = 'OPEN' "
                + "  AND i.attempt_count > 0 LIMIT 1) AS overdue_currency "
                + "FROM businesses b LEFT JOIN business_subscriptions s ON s.business_id = b.id "
                + "LEFT JOIN billing_plans p ON p.id = s.plan_id "
                + "LEFT JOIN salon_price_overrides o ON o.business_id = b.id AND o.kind = 'PLAN' AND o.ref_id = p.id WHERE 1 = 1 ");
        if (country != null && !country.isBlank()) {
            sql.append("AND b.country_code = ? ");
            args.add(country.toUpperCase());
        }
        if (status != null && !status.isBlank()) {
            if ("NONE".equalsIgnoreCase(status)) sql.append("AND s.status IS NULL ");
            else {
                sql.append("AND s.status = ? ");
                args.add(status.toUpperCase());
            }
        }
        if (q != null && !q.isBlank()) {
            sql.append("AND lower(b.name) LIKE ? ESCAPE '\\' ");
            args.add("%" + q.toLowerCase().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%");
        }
        sql.append("ORDER BY b.name LIMIT ?");
        String finalSql = sql.toString();
        args.add(Math.max(1, Math.min(limit, 500)));
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : jdbc.queryForList(finalSql, args.toArray())) {
            Map<String, Object> m = new LinkedHashMap<>();
            String st = (String) r.get("status");
            BigDecimal price = (BigDecimal) r.get("monthly_price");
            boolean paying = "ACTIVE".equals(st) || "PAST_DUE".equals(st);
            boolean cancelling = Boolean.TRUE.equals(r.get("cancel_at_period_end"));
            m.put("id", String.valueOf(r.get("public_id")));
            m.put("name", r.get("name"));
            m.put("country", r.get("country_code"));
            m.put("status", st == null ? "NONE" : st);
            m.put("planKey", r.get("plan_key"));
            m.put("planName", r.get("name_en") != null ? r.get("name_en") : r.get("name_az"));
            m.put("cancelAtPeriodEnd", cancelling);
            m.put("currentPeriodEnd", r.get("current_period_end") == null ? null : r.get("current_period_end").toString());
            m.put("graceUntil", r.get("grace_until") == null ? null : r.get("grace_until").toString());
            m.put("mrr", paying && price != null ? price : BigDecimal.ZERO);
            m.put("currency", r.get("plan_currency"));
            m.put("priceOverridden", r.get("price_overridden"));
            m.put("overdue", r.get("overdue"));
            m.put("overdueCurrency", r.get("overdue_currency"));
            out.add(m);
        }
        return out;
    }

    /** Totals for the admin Billing summary: MRR and overdue by currency, subscribers, commission by country/month. */
    public Map<String, Object> adminSummary() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("mrr", jdbc.queryForList(
                "SELECT COALESCE(o.currency, p.currency) AS currency, SUM(COALESCE(o.amount, p.monthly_price)) AS amount, "
                + "COUNT(*) AS salons FROM business_subscriptions s JOIN billing_plans p ON p.id = s.plan_id "
                + "LEFT JOIN salon_price_overrides o ON o.business_id = s.business_id AND o.kind = 'PLAN' AND o.ref_id = p.id "
                + "WHERE s.status IN ('ACTIVE', 'PAST_DUE') AND COALESCE(o.amount, p.monthly_price) > 0 "
                + "GROUP BY 1 ORDER BY 1"));
        // Per plan: how many salons sit on it and what it brings in per month. mrr = sum of the plan's monthly price
        // (the salon's own override when it has one) of ACTIVE and PAST_DUE subscriptions, in the plan's currency; null when
        // the subscription has no priced plan row. trialing = salons still in their trial. Real (non-test) salons only.
        out.put("byPlan", jdbc.queryForList(
                "SELECT COALESCE(p.plan_key, s.plan_key) AS \"planKey\", COUNT(*) AS total, "
                + "COUNT(*) FILTER (WHERE s.status IN ('ACTIVE', 'PAST_DUE')) AS salons, "
                + "COUNT(*) FILTER (WHERE s.status = 'TRIALING') AS trialing, "
                + "CASE WHEN MAX(p.id) IS NULL THEN NULL ELSE COALESCE(SUM(COALESCE(o.amount, p.monthly_price)) "
                + "   FILTER (WHERE s.status IN ('ACTIVE', 'PAST_DUE')), 0) END AS mrr, "
                + "MAX(COALESCE(o.currency, p.currency)) AS currency "
                + "FROM business_subscriptions s JOIN businesses b ON b.id = s.business_id AND NOT COALESCE(b.is_test, FALSE) "
                + "LEFT JOIN billing_plans p ON p.id = s.plan_id "
                + "LEFT JOIN salon_price_overrides o ON o.business_id = s.business_id AND o.kind = 'PLAN' AND o.ref_id = p.id "
                + "GROUP BY COALESCE(p.plan_key, s.plan_key), p.currency ORDER BY 1, 6"));
        out.put("overdue", jdbc.queryForList(
                "SELECT currency, SUM(amount_due) AS amount, COUNT(DISTINCT business_id) AS salons FROM billing_invoices "
                + "WHERE status = 'OPEN' AND attempt_count > 0 GROUP BY currency ORDER BY currency"));
        out.put("byStatus", jdbc.queryForList(
                "SELECT status, COUNT(*) AS salons FROM business_subscriptions GROUP BY status ORDER BY status"));
        out.put("commissionByMonth", jdbc.queryForList(
                "SELECT to_char(period, 'YYYY-MM') AS month, country_code AS country, currency, "
                + "COUNT(*) AS salons, SUM(bookings_count) AS bookings, SUM(base_amount) AS base, "
                + "SUM(commission_amount) AS commission, "
                + "SUM(CASE WHEN status = 'INVOICED' THEN commission_amount ELSE 0 END) AS invoiced "
                + "FROM commission_statements GROUP BY 1, 2, 3 ORDER BY 1 DESC, 2 LIMIT 120"));
        out.put("packRevenue", jdbc.queryForList(
                "SELECT currency, channel, COUNT(*) AS purchases, SUM(amount) AS amount FROM message_pack_purchases "
                + "WHERE status = 'PAID' GROUP BY currency, channel ORDER BY currency, channel"));
        out.put("promotionRevenue", jdbc.queryForList(
                "SELECT currency, COUNT(*) AS purchases, SUM(amount) AS amount FROM salon_promotions "
                + "WHERE source = 'PAID' AND status IN ('ACTIVE', 'PAUSED', 'ENDED') GROUP BY currency ORDER BY currency"));
        out.put("graceDays", subscriptions.graceDays());
        out.put("generatedAt", LocalDateTime.now(ZoneOffset.UTC).toString());
        return out;
    }

    /** Commission statements across salons for one month (admin totals), without per-appointment lines. */
    public List<Map<String, Object>> adminCommissions(String month, String country) {
        List<Object> args = new ArrayList<>();
        String sql = "SELECT b.public_id, b.name, c.country_code, to_char(c.period, 'YYYY-MM') AS month, c.pct, "
                + "c.bookings_count, c.base_amount, c.commission_amount, c.currency, c.status "
                + "FROM commission_statements c JOIN businesses b ON b.id = c.business_id WHERE 1 = 1 ";
        if (month != null && !month.isBlank()) {
            sql += "AND to_char(c.period, 'YYYY-MM') = ? ";
            args.add(month);
        }
        if (country != null && !country.isBlank()) {
            sql += "AND c.country_code = ? ";
            args.add(country.toUpperCase());
        }
        sql += "ORDER BY c.period DESC, c.commission_amount DESC LIMIT 500";
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : jdbc.queryForList(sql, args.toArray())) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("salonId", String.valueOf(r.get("public_id")));
            m.put("salon", r.get("name"));
            m.put("country", r.get("country_code"));
            m.put("month", r.get("month"));
            m.put("pct", r.get("pct"));
            m.put("bookings", r.get("bookings_count"));
            m.put("base", r.get("base_amount"));
            m.put("commission", r.get("commission_amount"));
            m.put("currency", r.get("currency"));
            m.put("status", r.get("status"));
            out.add(m);
        }
        return out;
    }
}
