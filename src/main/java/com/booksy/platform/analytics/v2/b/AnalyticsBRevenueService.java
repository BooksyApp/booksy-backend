package com.booksy.platform.analytics.v2.b;

import static com.booksy.platform.analytics.v2.b.AnalyticsBKit.bucket;
import static com.booksy.platform.analytics.v2.b.AnalyticsBKit.d;
import static com.booksy.platform.analytics.v2.b.AnalyticsBKit.day;
import static com.booksy.platform.analytics.v2.b.AnalyticsBKit.map;
import static com.booksy.platform.analytics.v2.b.AnalyticsBKit.money;
import static com.booksy.platform.analytics.v2.b.AnalyticsBKit.n;
import static com.booksy.platform.analytics.v2.b.AnalyticsBKit.realBiz;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Service;

/** Revenue and finance panels (domain 5): GMV, commission, subscriptions, dunning, payables, wallet, net revenue, unit economics. */
@Service
public class AnalyticsBRevenueService {

    private static final String PLAN_PRICE = "COALESCE(o.amount, p.monthly_price)";
    private static final String SUBS_FROM = "FROM business_subscriptions s JOIN businesses b ON b.id = s.business_id "
            + "JOIN billing_plans p ON p.id = s.plan_id "
            + "LEFT JOIN salon_price_overrides o ON o.business_id = s.business_id AND o.kind = 'PLAN' AND o.ref_id = p.id ";

    private final AnalyticsBKit kit;

    public AnalyticsBRevenueService(AnalyticsBKit kit) {
        this.kit = kit;
    }

    // ----- shared money queries -----

    private BigDecimal gmv(AnalyticsBCtx c) {
        return kit.jdbc().queryForObject("SELECT COALESCE(SUM(x.total), 0) FROM sales x JOIN businesses b ON b.id = x.business_id "
                + "WHERE x.status = 'COMPLETED' AND x.sale_date >= ? AND x.sale_date <= ?" + realBiz("b"),
                BigDecimal.class, c.w().fromDate(), c.w().toDate(), c.test());
    }

    private long salesCount(AnalyticsBCtx c) {
        Long v = kit.jdbc().queryForObject("SELECT COUNT(*) FROM sales x JOIN businesses b ON b.id = x.business_id "
                + "WHERE x.status = 'COMPLETED' AND x.sale_date >= ? AND x.sale_date <= ?" + realBiz("b"),
                Long.class, c.w().fromDate(), c.w().toDate(), c.test());
        return v == null ? 0 : v;
    }

    private BigDecimal commission(AnalyticsBCtx c) {
        return kit.jdbc().queryForObject("SELECT COALESCE(SUM(x.commission_amount), 0) FROM settlement_items x "
                + "JOIN businesses b ON b.id = x.business_id WHERE x.status <> 'VOID' AND x.created_at >= ? AND x.created_at < ?" + realBiz("b"),
                BigDecimal.class, c.w().start(), c.w().end(), c.test());
    }

    private static Map<String, Object> takeRate(BigDecimal commission, BigDecimal gmv, long sales) {
        Double v = gmv == null || gmv.signum() <= 0 ? null : Math.round(commission.doubleValue() * 1000.0 / gmv.doubleValue()) / 10.0;
        return map("v", v, "commission", money(commission), "gmv", money(gmv), "n", sales);
    }

    private List<Map<String, Object>> mrrByCurrency(boolean test, String statuses) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : kit.rows("SELECT COALESCE(o.currency, p.currency) AS currency, SUM(" + PLAN_PRICE + ") AS v "
                + SUBS_FROM + "WHERE s.status IN (" + statuses + ") AND " + PLAN_PRICE + " > 0" + realBiz("b")
                + " GROUP BY 1 ORDER BY 1", test)) {
            out.add(map("currency", r.get("currency"), "v", money(r.get("v"))));
        }
        return out;
    }

    private static List<Map<String, Object>> times12(List<Map<String, Object>> mrr) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> m : mrr) out.add(map("currency", m.get("currency"), "v", money(d(m.get("v")) * 12)));
        return out;
    }

    /** Net revenue components for the window (AZN). */
    Map<String, Object> netComponents(AnalyticsBCtx c) {
        var w = c.w();
        BigDecimal pay = kit.jdbc().queryForObject("SELECT COALESCE(SUM(x.commission_amount), 0) FROM settlement_items x JOIN businesses b ON b.id = x.business_id "
                + "WHERE x.kind = 'PAYMENT' AND x.status <> 'VOID' AND x.created_at >= ? AND x.created_at < ?" + realBiz("b"),
                BigDecimal.class, w.start(), w.end(), c.test());
        BigDecimal refund = kit.jdbc().queryForObject("SELECT COALESCE(SUM(x.commission_amount), 0) FROM settlement_items x JOIN businesses b ON b.id = x.business_id "
                + "WHERE x.kind = 'REFUND' AND x.status <> 'VOID' AND x.created_at >= ? AND x.created_at < ?" + realBiz("b"),
                BigDecimal.class, w.start(), w.end(), c.test());
        BigDecimal subs = kit.jdbc().queryForObject("SELECT COALESCE(SUM(i.amount_paid), 0) FROM billing_invoices i JOIN businesses b ON b.id = i.business_id "
                + "WHERE i.paid_at >= ? AND i.paid_at < ? AND i.currency = 'AZN'" + realBiz("b"), BigDecimal.class, w.start(), w.end(), c.test());
        BigDecimal ads = kit.jdbc().queryForObject("SELECT COALESCE(SUM(x.amount), 0) FROM salon_promotions x JOIN businesses b ON b.id = x.business_id "
                + "WHERE x.source = 'PAID' AND x.status IN ('ACTIVE', 'PAUSED', 'ENDED') AND x.currency = 'AZN' AND x.created_at >= ? AND x.created_at < ?" + realBiz("b"),
                BigDecimal.class, w.start(), w.end(), c.test());
        BigDecimal packs = kit.jdbc().queryForObject("SELECT COALESCE(SUM(x.amount), 0) FROM message_pack_purchases x JOIN businesses b ON b.id = x.business_id "
                + "WHERE x.status = 'PAID' AND x.currency = 'AZN' AND x.paid_at >= ? AND x.paid_at < ?" + realBiz("b"),
                BigDecimal.class, w.start(), w.end(), c.test());
        BigDecimal credits = kit.jdbc().queryForObject("SELECT COALESCE(SUM(x.amount), 0) FROM billing_credits x JOIN businesses b ON b.id = x.business_id "
                + "WHERE x.currency = 'AZN' AND x.created_at >= ? AND x.created_at < ?" + realBiz("b"), BigDecimal.class, w.start(), w.end(), c.test());
        BigDecimal rewards = kit.jdbc().queryForObject("SELECT COALESCE(SUM(COALESCE(u.reward_amount, 0) + COALESCE(u.new_user_reward, 0)), 0) FROM referral_usages u "
                + "WHERE u.reward_applied_at >= ? AND u.reward_applied_at < ?", BigDecimal.class, w.start(), w.end());
        BigDecimal incentives = credits.add(rewards);
        BigDecimal net = pay.add(refund).add(subs).add(ads).add(packs).subtract(incentives);
        List<Map<String, Object>> comps = new ArrayList<>();
        comps.add(map("key", "commission", "v", money(pay), "sign", 1));
        comps.add(map("key", "refunds", "v", money(refund.abs()), "sign", -1));
        comps.add(map("key", "subscriptions", "v", money(subs), "sign", 1));
        comps.add(map("key", "ads", "v", money(ads), "sign", 1));
        comps.add(map("key", "messagePacks", "v", money(packs), "sign", 1));
        comps.add(map("key", "credits", "v", money(incentives), "sign", -1));
        return map("components", comps, "net", money(net));
    }

    // ----- summary -----

    public Map<String, Object> summary(AnalyticsBCtx c) {
        BigDecimal gmv = gmv(c);
        BigDecimal com = commission(c);
        List<Map<String, Object>> mrr = mrrByCurrency(c.test(), "'ACTIVE', 'PAST_DUE'");
        BigDecimal payables = kit.jdbc().queryForObject("SELECT COALESCE(SUM(x.net_amount), 0) FROM settlement_items x JOIN businesses b ON b.id = x.business_id "
                + "WHERE x.status = 'PENDING'" + realBiz("b"), BigDecimal.class, c.test());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("gmvPaid", money(gmv));
        out.put("commission", money(com));
        out.put("takeRate", takeRate(com, gmv, salesCount(c)));
        out.put("mrr", mrr);
        out.put("arr", times12(mrr));
        out.put("netRevenue", netComponents(c).get("net"));
        out.put("payablesOutstanding", money(payables));
        out.put("walletLiability", walletLiability(c.test()));
        out.put("series", map("gmv", gmvSeries(c), "commission", commissionSeries(c)));
        return out;
    }

    private List<Map<String, Object>> walletLiability(boolean test) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : kit.rows("SELECT w.currency, COALESCE(SUM(w.balance), 0) AS v FROM booqi_wallets w JOIN users u ON u.id = w.user_id "
                + "WHERE (? OR NOT COALESCE(u.is_test, FALSE)) GROUP BY w.currency ORDER BY 1", test)) {
            out.add(map("currency", r.get("currency"), "v", money(r.get("v"))));
        }
        return out;
    }

    private List<Map<String, Object>> gmvSeries(AnalyticsBCtx c) {
        return kit.series(c, "SELECT " + bucket("x.sale_date", c.grain()) + " AS t, SUM(x.total) AS v, COUNT(*) AS sales "
                + "FROM sales x JOIN businesses b ON b.id = x.business_id WHERE x.status = 'COMPLETED' AND x.sale_date >= ? AND x.sale_date <= ?"
                + realBiz("b") + " GROUP BY 1",
                new Object[] {c.w().fromDate(), c.w().toDate(), c.test()}, "v", "sales");
    }

    private List<Map<String, Object>> commissionSeries(AnalyticsBCtx c) {
        return kit.series(c, "SELECT " + bucket(day("x.created_at"), c.grain()) + " AS t, SUM(x.commission_amount) AS v "
                + "FROM settlement_items x JOIN businesses b ON b.id = x.business_id WHERE x.status <> 'VOID' AND x.created_at >= ? AND x.created_at < ?"
                + realBiz("b") + " GROUP BY 1",
                new Object[] {c.w().start(), c.w().end(), c.test()}, "v");
    }

    public Map<String, Object> gmvPanel(AnalyticsBCtx c) {
        BigDecimal gmv = gmv(c);
        List<Map<String, Object>> byMethod = new ArrayList<>();
        BigDecimal total = BigDecimal.ZERO;
        List<Map<String, Object>> rows = kit.rows("SELECT COALESCE(NULLIF(x.payment_method, ''), 'UNKNOWN') AS method, SUM(x.total) AS v FROM sales x JOIN businesses b ON b.id = x.business_id "
                + "WHERE x.status = 'COMPLETED' AND x.sale_date >= ? AND x.sale_date <= ?" + realBiz("b") + " GROUP BY 1 ORDER BY 2 DESC",
                c.w().fromDate(), c.w().toDate(), c.test());
        for (Map<String, Object> r : rows) total = total.add((BigDecimal) r.get("v"));
        for (Map<String, Object> r : rows) {
            byMethod.add(map("method", r.get("method"), "v", money(r.get("v")), "share", AnalyticsBStats.pct(Math.round(d(r.get("v")) * 100), Math.round(total.doubleValue() * 100))));
        }
        Map<String, Object> ex = kit.jdbc().queryForMap("SELECT COALESCE(SUM(x.tip_amount), 0) AS tips, COALESCE(SUM(x.tax_amount), 0) AS tax FROM sales x JOIN businesses b ON b.id = x.business_id "
                + "WHERE x.status = 'COMPLETED' AND x.sale_date >= ? AND x.sale_date <= ?" + realBiz("b"), c.w().fromDate(), c.w().toDate(), c.test());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("total", money(gmv));
        out.put("sales", salesCount(c));
        out.put("series", gmvSeries(c));
        out.put("byMethod", byMethod);
        out.put("tips", money(ex.get("tips")));
        out.put("tax", money(ex.get("tax")));
        return out;
    }

    public Map<String, Object> commissionPanel(AnalyticsBCtx c) {
        BigDecimal gmv = gmv(c);
        BigDecimal com = commission(c);
        List<Map<String, Object>> series = commissionSeries(c);
        List<Map<String, Object>> gs = gmvSeries(c);
        for (int i = 0; i < series.size(); i++) {
            double g = d(gs.get(i).get("v"));
            double v = d(series.get(i).get("v"));
            series.get(i).put("gmv", g);
            series.get(i).put("takeRate", g > 0 ? Math.round(v * 1000.0 / g) / 10.0 : null);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("total", money(com));
        out.put("takeRate", takeRate(com, gmv, salesCount(c)));
        out.put("series", series);
        List<Map<String, Object>> byKind = new ArrayList<>();
        for (Map<String, Object> r : kit.rows("SELECT x.kind, COALESCE(SUM(x.commission_amount), 0) AS v FROM settlement_items x JOIN businesses b ON b.id = x.business_id "
                + "WHERE x.status <> 'VOID' AND x.created_at >= ? AND x.created_at < ?" + realBiz("b") + " GROUP BY 1 ORDER BY 1",
                c.w().start(), c.w().end(), c.test())) {
            byKind.add(map("kind", r.get("kind"), "v", money(r.get("v"))));
        }
        out.put("byKind", byKind);
        return out;
    }

    // ----- subscriptions -----

    public Map<String, Object> subscriptions(AnalyticsBCtx c) {
        List<Map<String, Object>> mrr = mrrByCurrency(c.test(), "'ACTIVE', 'PAST_DUE'");
        List<Map<String, Object>> trial = mrrByCurrency(c.test(), "'TRIALING'");
        List<Map<String, Object>> byPlan = new ArrayList<>();
        for (Map<String, Object> r : kit.rows("SELECT COALESCE(p.plan_key, s.plan_key) AS plan, s.status, COUNT(*) AS cnt, "
                + "CASE WHEN s.status IN ('ACTIVE', 'PAST_DUE') THEN SUM(" + PLAN_PRICE + ") END AS mrr, MAX(COALESCE(o.currency, p.currency)) AS currency "
                + "FROM business_subscriptions s JOIN businesses b ON b.id = s.business_id LEFT JOIN billing_plans p ON p.id = s.plan_id "
                + "LEFT JOIN salon_price_overrides o ON o.business_id = s.business_id AND o.kind = 'PLAN' AND o.ref_id = p.id "
                + "WHERE TRUE" + realBiz("b") + " GROUP BY 1, 2 ORDER BY 1, 2", c.test())) {
            byPlan.add(map("plan", r.get("plan"), "status", r.get("status"), "count", n(r.get("cnt")),
                    "mrr", r.get("mrr") == null ? null : money(r.get("mrr")), "currency", r.get("currency")));
        }
        Map<String, Object> ex = kit.jdbc().queryForMap("SELECT COUNT(*) FILTER (WHERE s.cancel_at_period_end AND s.status IN ('ACTIVE', 'PAST_DUE')) AS cape, "
                + "COUNT(*) FILTER (WHERE s.created_at >= ? AND s.created_at < ?) AS started, "
                + "COUNT(*) FILTER (WHERE s.status = 'CANCELLED' AND s.updated_at >= ? AND s.updated_at < ?) AS ended "
                + "FROM business_subscriptions s JOIN businesses b ON b.id = s.business_id WHERE TRUE" + realBiz("b"),
                c.w().start(), c.w().end(), c.w().start(), c.w().end(), c.test());
        c.note("Plan changes and exact churn dates are not recorded (subscription_events missing): endedInRange uses the last update of cancelled subscriptions.");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("mrr", mrr);
        out.put("arr", times12(mrr));
        out.put("trialMrr", trial);
        out.put("byPlan", byPlan);
        out.put("cancelAtPeriodEnd", n(ex.get("cape")));
        out.put("startedInRange", n(ex.get("started")));
        out.put("endedInRange", n(ex.get("ended")));
        return out;
    }

    public Map<String, Object> trialConversion(AnalyticsBCtx c) {
        String paid = "EXISTS (SELECT 1 FROM billing_invoices i WHERE i.business_id = s.business_id AND i.paid_at IS NOT NULL "
                + "AND i.amount_paid > 0 AND i.paid_at >= s.trial_end - interval '3 days')";
        List<Map<String, Object>> byPlan = new ArrayList<>();
        long ended = 0;
        long paidN = 0;
        for (Map<String, Object> r : kit.rows("SELECT COALESCE(p.plan_key, s.plan_key) AS plan, COUNT(*) AS ended, COUNT(*) FILTER (WHERE " + paid + ") AS paid "
                + "FROM business_subscriptions s JOIN businesses b ON b.id = s.business_id LEFT JOIN billing_plans p ON p.id = s.plan_id "
                + "WHERE s.trial_end IS NOT NULL AND s.trial_end >= ? AND s.trial_end < LEAST(?, now())" + realBiz("b") + " GROUP BY 1 ORDER BY 1",
                c.w().start(), c.w().end(), c.test())) {
            long e = n(r.get("ended"));
            long p = n(r.get("paid"));
            ended += e;
            paidN += p;
            byPlan.add(map("plan", r.get("plan"), "ended", e, "paid", p, "rate", AnalyticsBStats.rate(p, e)));
        }
        List<Map<String, Object>> open = new ArrayList<>();
        for (Map<String, Object> r : kit.rows("SELECT COALESCE(p.plan_key, s.plan_key) AS plan, GREATEST(0, CEIL(EXTRACT(EPOCH FROM (s.trial_end - now())) / 86400.0))::int AS days "
                + "FROM business_subscriptions s JOIN businesses b ON b.id = s.business_id LEFT JOIN billing_plans p ON p.id = s.plan_id "
                + "WHERE s.status = 'TRIALING' AND s.trial_end > now()" + realBiz("b") + " ORDER BY s.trial_end LIMIT 50", c.test())) {
            open.add(map("plan", r.get("plan"), "daysLeft", n(r.get("days"))));
        }
        c.note("Approximation: converted = a paid invoice exists from 3 days before the trial end on. Exact numbers need subscription_events.");
        return map("trialsEnded", ended, "paid", paidN, "rate", AnalyticsBStats.rate(paidN, ended), "byPlan", byPlan, "openTrials", open);
    }

    public Map<String, Object> dunning(AnalyticsBCtx c) {
        Map<String, Object> pd = kit.jdbc().queryForMap("SELECT COUNT(*) AS cnt, COALESCE(SUM(" + PLAN_PRICE + "), 0) AS risk "
                + SUBS_FROM + "WHERE s.status = 'PAST_DUE'" + realBiz("b"), c.test());
        List<Map<String, Object>> list = new ArrayList<>();
        for (Map<String, Object> r : kit.rows("SELECT b.public_id, COALESCE(p.plan_key, s.plan_key) AS plan, s.past_due_since, s.grace_until, "
                + "COALESCE((SELECT SUM(i.amount_due) FROM billing_invoices i WHERE i.business_id = s.business_id AND i.status = 'OPEN' AND i.attempt_count > 0), 0) AS due "
                + "FROM business_subscriptions s JOIN businesses b ON b.id = s.business_id LEFT JOIN billing_plans p ON p.id = s.plan_id "
                + "WHERE s.status = 'PAST_DUE'" + realBiz("b") + " ORDER BY s.past_due_since NULLS LAST LIMIT 50", c.test())) {
            Object since = r.get("past_due_since");
            Long days = since == null ? null : Math.max(0, (System.currentTimeMillis() - ((java.sql.Timestamp) since).getTime()) / 86_400_000L);
            list.add(map("salonId", String.valueOf(r.get("public_id")), "plan", r.get("plan"), "pastDueSince", since == null ? null : since.toString(),
                    "graceUntil", r.get("grace_until") == null ? null : r.get("grace_until").toString(), "daysPastDue", days, "amountDue", money(r.get("due"))));
        }
        Map<String, Object> rec = kit.jdbc().queryForMap("SELECT COUNT(*) AS retried, COUNT(*) FILTER (WHERE i.paid_at IS NOT NULL) AS paid "
                + "FROM billing_invoices i JOIN businesses b ON b.id = i.business_id WHERE i.attempt_count > 1 AND i.created_at >= ? AND i.created_at < ?" + realBiz("b"),
                c.w().start(), c.w().end(), c.test());
        Long grace = kit.jdbc().queryForObject("SELECT COUNT(*) FROM business_subscriptions s JOIN businesses b ON b.id = s.business_id "
                + "WHERE s.status = 'PAST_DUE' AND s.grace_until > now() AND s.grace_until < now() + interval '7 days'" + realBiz("b"), Long.class, c.test());
        List<Map<String, Object>> inv = new ArrayList<>();
        for (Map<String, Object> r : kit.rows("SELECT i.status, COUNT(*) AS cnt, COALESCE(SUM(i.amount_due), 0) AS amount FROM billing_invoices i JOIN businesses b ON b.id = i.business_id "
                + "WHERE i.created_at >= ? AND i.created_at < ?" + realBiz("b") + " GROUP BY 1 ORDER BY 1", c.w().start(), c.w().end(), c.test())) {
            inv.add(map("status", r.get("status"), "count", n(r.get("cnt")), "amount", money(r.get("amount"))));
        }
        return map("pastDue", map("count", n(pd.get("cnt")), "mrrAtRisk", money(pd.get("risk"))), "list", list,
                "recovery", AnalyticsBStats.rate(n(rec.get("paid")), n(rec.get("retried"))), "graceExpiring7d", grace == null ? 0 : grace,
                "invoicesByStatus", inv);
    }

    // ----- payables and payouts -----

    private static final String[] AGE_LABELS = {"0_7", "8_14", "15_30", "31_60", "60plus"};

    public Map<String, Object> payables(AnalyticsBCtx c) {
        Map<String, Object> r = kit.jdbc().queryForMap("SELECT COALESCE(SUM(x.net_amount), 0) AS total, COUNT(*) AS cnt, "
                + "COALESCE(MAX(EXTRACT(EPOCH FROM (now() - x.created_at)) / 86400.0), 0) AS oldest, "
                + "COALESCE(SUM(x.net_amount) FILTER (WHERE x.created_at >= now() - interval '8 days'), 0) AS a0, COUNT(*) FILTER (WHERE x.created_at >= now() - interval '8 days') AS c0, "
                + "COALESCE(SUM(x.net_amount) FILTER (WHERE x.created_at < now() - interval '8 days' AND x.created_at >= now() - interval '15 days'), 0) AS a1, "
                + "COUNT(*) FILTER (WHERE x.created_at < now() - interval '8 days' AND x.created_at >= now() - interval '15 days') AS c1, "
                + "COALESCE(SUM(x.net_amount) FILTER (WHERE x.created_at < now() - interval '15 days' AND x.created_at >= now() - interval '31 days'), 0) AS a2, "
                + "COUNT(*) FILTER (WHERE x.created_at < now() - interval '15 days' AND x.created_at >= now() - interval '31 days') AS c2, "
                + "COALESCE(SUM(x.net_amount) FILTER (WHERE x.created_at < now() - interval '31 days' AND x.created_at >= now() - interval '61 days'), 0) AS a3, "
                + "COUNT(*) FILTER (WHERE x.created_at < now() - interval '31 days' AND x.created_at >= now() - interval '61 days') AS c3, "
                + "COALESCE(SUM(x.net_amount) FILTER (WHERE x.created_at < now() - interval '61 days'), 0) AS a4, COUNT(*) FILTER (WHERE x.created_at < now() - interval '61 days') AS c4 "
                + "FROM settlement_items x JOIN businesses b ON b.id = x.business_id WHERE x.status = 'PENDING'" + realBiz("b"), c.test());
        List<Map<String, Object>> aging = new ArrayList<>();
        for (int i = 0; i < AGE_LABELS.length; i++) aging.add(map("bucket", AGE_LABELS[i], "amount", money(r.get("a" + i)), "count", n(r.get("c" + i))));
        List<Map<String, Object>> sent = kit.series(c, "SELECT " + bucket(day("x.paid_at"), c.grain()) + " AS t, SUM(x.net_amount) AS v, COUNT(*) AS batches "
                + "FROM payout_batches x JOIN businesses b ON b.id = x.business_id WHERE x.status = 'PAID' AND x.paid_at >= ? AND x.paid_at < ?" + realBiz("b") + " GROUP BY 1",
                new Object[] {c.w().start(), c.w().end(), c.test()}, "v", "batches");
        double sentTotal = 0;
        long batches = 0;
        for (Map<String, Object> s : sent) {
            sentTotal += d(s.get("v"));
            batches += n(s.get("batches"));
        }
        List<Map<String, Object>> byStatus = new ArrayList<>();
        for (Map<String, Object> s : kit.rows("SELECT x.status, COUNT(*) AS cnt, COALESCE(SUM(x.net_amount), 0) AS amount FROM payout_batches x JOIN businesses b ON b.id = x.business_id "
                + "WHERE x.created_at >= ? AND x.created_at < ?" + realBiz("b") + " GROUP BY 1 ORDER BY 1", c.w().start(), c.w().end(), c.test())) {
            byStatus.add(map("status", s.get("status"), "count", n(s.get("cnt")), "amount", money(s.get("amount"))));
        }
        return map("outstanding", money(r.get("total")), "count", n(r.get("cnt")), "oldestDays", Math.round(d(r.get("oldest")) * 10) / 10.0,
                "aging", aging, "sent", map("total", Math.round(sentTotal * 100) / 100.0, "batches", batches, "series", sent), "batchesByStatus", byStatus);
    }

    public Map<String, Object> refunds(AnalyticsBCtx c) {
        Map<String, Object> r = kit.jdbc().queryForMap("SELECT COUNT(*) AS cnt, COALESCE(SUM(x.amount), 0) AS amount FROM refunds x JOIN businesses b ON b.id = x.business_id "
                + "WHERE x.created_at >= ? AND x.created_at < ?" + realBiz("b"), c.w().start(), c.w().end(), c.test());
        return map("count", n(r.get("cnt")), "amount", money(r.get("amount")), "rate", AnalyticsBStats.rate(n(r.get("cnt")), salesCount(c)),
                "series", kit.series(c, "SELECT " + bucket(day("x.created_at"), c.grain()) + " AS t, SUM(x.amount) AS v, COUNT(*) AS count FROM refunds x JOIN businesses b ON b.id = x.business_id "
                        + "WHERE x.created_at >= ? AND x.created_at < ?" + realBiz("b") + " GROUP BY 1", new Object[] {c.w().start(), c.w().end(), c.test()}, "v", "count"),
                "byStatus", kit.keyCounts("SELECT x.status AS k, COUNT(*) AS c FROM refunds x JOIN businesses b ON b.id = x.business_id WHERE x.created_at >= ? AND x.created_at < ?"
                        + realBiz("b") + " GROUP BY 1 ORDER BY 2 DESC", c.w().start(), c.w().end(), c.test()),
                "byReason", kit.keyCounts("SELECT COALESCE(NULLIF(x.reason, ''), 'UNKNOWN') AS k, COUNT(*) AS c FROM refunds x JOIN businesses b ON b.id = x.business_id WHERE x.created_at >= ? AND x.created_at < ?"
                        + realBiz("b") + " GROUP BY 1 ORDER BY 2 DESC LIMIT 20", c.w().start(), c.w().end(), c.test()));
    }

    // ----- wallet, gift cards -----

    public Map<String, Object> wallet(AnalyticsBCtx c) {
        Map<String, Object> wc = kit.jdbc().queryForMap("SELECT COUNT(*) AS wallets FROM booqi_wallets w JOIN users u ON u.id = w.user_id WHERE w.balance > 0 AND (? OR NOT COALESCE(u.is_test, FALSE))", c.test());
        Map<String, Object> tp = kit.jdbc().queryForMap("SELECT COALESCE(SUM(t.amount), 0) AS amount, COUNT(*) AS cnt FROM booqi_wallet_topups t JOIN booqi_wallets w ON w.id = t.wallet_id "
                + "JOIN users u ON u.id = w.user_id WHERE t.paid_at >= ? AND t.paid_at < ? AND (? OR NOT COALESCE(u.is_test, FALSE))", c.w().start(), c.w().end(), c.test());
        List<Map<String, Object>> tps = kit.series(c, "SELECT " + bucket(day("t.paid_at"), c.grain()) + " AS t, SUM(t.amount) AS v, COUNT(*) AS count FROM booqi_wallet_topups t JOIN booqi_wallets w ON w.id = t.wallet_id "
                + "JOIN users u ON u.id = w.user_id WHERE t.paid_at >= ? AND t.paid_at < ? AND (? OR NOT COALESCE(u.is_test, FALSE)) GROUP BY 1",
                new Object[] {c.w().start(), c.w().end(), c.test()}, "v", "count");
        Map<String, Object> gc = kit.jdbc().queryForMap("SELECT COALESCE(SUM(g.balance) FILTER (WHERE g.status = 'ACTIVE'), 0) AS outstanding, "
                + "COALESCE(SUM(g.initial_amount) FILTER (WHERE g.created_at >= ? AND g.created_at < ?), 0) AS issued_value, "
                + "COUNT(*) FILTER (WHERE g.created_at >= ? AND g.created_at < ?) AS issued_count, "
                + "COALESCE(SUM(g.initial_amount - g.balance), 0) AS redeemed_total "
                + "FROM gift_cards g JOIN businesses b ON b.id = g.business_id WHERE TRUE" + realBiz("b"),
                c.w().start(), c.w().end(), c.w().start(), c.w().end(), c.test());
        Long sold = kit.jdbc().queryForObject("SELECT COUNT(*) FROM gift_card_orders o JOIN businesses b ON b.id = o.business_id WHERE o.paid_at >= ? AND o.paid_at < ?" + realBiz("b"),
                Long.class, c.w().start(), c.w().end(), c.test());
        List<Map<String, Object>> byStatus = new ArrayList<>();
        for (Map<String, Object> r : kit.rows("SELECT g.status, COUNT(*) AS cnt, COALESCE(SUM(g.balance), 0) AS balance FROM gift_cards g JOIN businesses b ON b.id = g.business_id WHERE TRUE"
                + realBiz("b") + " GROUP BY 1 ORDER BY 1", c.test())) {
            byStatus.add(map("status", r.get("status"), "count", n(r.get("cnt")), "balance", money(r.get("balance"))));
        }
        return map("liability", walletLiability(c.test()), "wallets", n(wc.get("wallets")),
                "topups", map("amount", money(tp.get("amount")), "count", n(tp.get("cnt")), "series", tps),
                "giftCards", map("outstanding", money(gc.get("outstanding")), "issuedValue", money(gc.get("issued_value")), "issuedCount", n(gc.get("issued_count")),
                        "redeemedValueAllTime", money(gc.get("redeemed_total")), "soldInRange", sold == null ? 0 : sold, "byStatus", byStatus));
    }

    public Map<String, Object> promoCost(AnalyticsBCtx c) {
        BigDecimal discount = kit.jdbc().queryForObject("SELECT COALESCE(SUM(a.list_price - a.price), 0) FROM appointments a JOIN businesses b ON b.id = a.business_id "
                + "WHERE a.promo_code IS NOT NULL AND a.promo_code <> '' AND a.list_price > a.price AND a.status <> 'CANCELLED' AND a.created_at >= ? AND a.created_at < ?" + realBiz("b"),
                BigDecimal.class, c.w().start(), c.w().end(), c.test());
        BigDecimal rewards = kit.jdbc().queryForObject("SELECT COALESCE(SUM(COALESCE(u.reward_amount, 0) + COALESCE(u.new_user_reward, 0)), 0) FROM referral_usages u "
                + "WHERE u.reward_applied_at >= ? AND u.reward_applied_at < ?", BigDecimal.class, c.w().start(), c.w().end());
        BigDecimal credits = kit.jdbc().queryForObject("SELECT COALESCE(SUM(x.amount), 0) FROM billing_credits x JOIN businesses b ON b.id = x.business_id "
                + "WHERE x.created_at >= ? AND x.created_at < ?" + realBiz("b"), BigDecimal.class, c.w().start(), c.w().end(), c.test());
        Map<String, Object> ads = kit.jdbc().queryForMap("SELECT COALESCE(SUM(x.amount) FILTER (WHERE x.source = 'PAID' AND x.status IN ('ACTIVE', 'PAUSED', 'ENDED')), 0) AS paid, "
                + "COUNT(*) FILTER (WHERE x.source = 'FREE_GRANT') AS granted, COUNT(*) AS cnt FROM salon_promotions x JOIN businesses b ON b.id = x.business_id "
                + "WHERE x.created_at >= ? AND x.created_at < ?" + realBiz("b"), c.w().start(), c.w().end(), c.test());
        Map<String, Object> packs = kit.jdbc().queryForMap("SELECT COALESCE(SUM(x.amount), 0) AS amount, COUNT(*) AS cnt FROM message_pack_purchases x JOIN businesses b ON b.id = x.business_id "
                + "WHERE x.status = 'PAID' AND x.paid_at >= ? AND x.paid_at < ?" + realBiz("b"), c.w().start(), c.w().end(), c.test());
        return map("promoDiscount", money(discount), "referralRewards", money(rewards), "billingCredits", money(credits),
                "ads", map("paid", money(ads.get("paid")), "grantedFree", n(ads.get("granted")), "count", n(ads.get("cnt"))),
                "messagePacks", map("amount", money(packs.get("amount")), "count", n(packs.get("cnt"))));
    }

    public Map<String, Object> netRevenue(AnalyticsBCtx c) {
        Map<String, Object> out = new LinkedHashMap<>(netComponents(c));
        List<Map<String, Object>> series = new ArrayList<>();
        for (var t : c.w().buckets(c.grain())) {
            var wb = new AnalyticsBWindow(t.isBefore(c.w().from()) ? c.w().from() : t,
                    "week".equals(c.grain()) ? (t.plusDays(6).isAfter(c.w().to()) ? c.w().to() : t.plusDays(6)) : t);
            series.add(map("t", t.toString(), "v", netComponents(c.forWindow(wb)).get("net")));
        }
        out.put("series", series);
        return out;
    }

    // ----- breakdown, unit economics -----

    public Map<String, Object> breakdown(AnalyticsBCtx c) {
        Map<String, Map<String, Object>> byDistrict = new LinkedHashMap<>();
        Map<String, Map<String, Object>> byCategory = new LinkedHashMap<>();
        for (Map<String, Object> r : kit.rows("SELECT COALESCE(NULLIF(btrim(b.district), ''), 'Naməlum') AS d, COALESCE(NULLIF(btrim(b.category), ''), 'Naməlum') AS cat, "
                + "COALESCE(SUM(x.total), 0) AS gmv, COUNT(DISTINCT b.id) AS salons, COUNT(*) AS n FROM sales x JOIN businesses b ON b.id = x.business_id "
                + "WHERE x.status = 'COMPLETED' AND x.sale_date >= ? AND x.sale_date <= ?" + realBiz("b") + " GROUP BY 1, 2",
                c.w().fromDate(), c.w().toDate(), c.test())) {
            add(byDistrict, "district", (String) r.get("d"), r);
            add(byCategory, "slug", (String) r.get("cat"), r);
        }
        for (Map<String, Object> r : kit.rows("SELECT COALESCE(NULLIF(btrim(b.district), ''), 'Naməlum') AS d, COALESCE(NULLIF(btrim(b.category), ''), 'Naməlum') AS cat, "
                + "COALESCE(SUM(x.commission_amount), 0) AS com FROM settlement_items x JOIN businesses b ON b.id = x.business_id "
                + "WHERE x.status <> 'VOID' AND x.created_at >= ? AND x.created_at < ?" + realBiz("b") + " GROUP BY 1, 2", c.w().start(), c.w().end(), c.test())) {
            addCom(byDistrict, "district", (String) r.get("d"), r);
            addCom(byCategory, "slug", (String) r.get("cat"), r);
        }
        List<Map<String, Object>> top = new ArrayList<>();
        BigDecimal total = gmv(c);
        double max = 0;
        for (Map<String, Object> r : kit.rows("SELECT b.public_id, b.name, SUM(x.total) AS gmv FROM sales x JOIN businesses b ON b.id = x.business_id "
                + "WHERE x.status = 'COMPLETED' AND x.sale_date >= ? AND x.sale_date <= ?" + realBiz("b") + " GROUP BY b.id ORDER BY 3 DESC LIMIT 10",
                c.w().fromDate(), c.w().toDate(), c.test())) {
            double g = d(r.get("gmv"));
            max = Math.max(max, g);
            top.add(map("salonId", String.valueOf(r.get("public_id")), "name", r.get("name"), "gmv", money(g),
                    "share", AnalyticsBStats.pct(Math.round(g * 100), Math.round(total.doubleValue() * 100))));
        }
        long live = kit.liveSalons(c.test());
        List<Map<String, Object>> arpuSeries = new ArrayList<>();
        for (var t : c.w().buckets(c.grain())) {
            var wb = new AnalyticsBWindow(t.isBefore(c.w().from()) ? c.w().from() : t,
                    "week".equals(c.grain()) ? (t.plusDays(6).isAfter(c.w().to()) ? c.w().to() : t.plusDays(6)) : t);
            arpuSeries.add(map("t", t.toString(), "v", live <= 0 ? null : Math.round(d(netComponents(c.forWindow(wb)).get("net")) / live * 100) / 100.0));
        }
        double net = d(netComponents(c).get("net"));
        c.note("ARPU divides by the live salons of today: the live count has no history.");
        return map("byDistrict", new ArrayList<>(byDistrict.values()), "byCategory", new ArrayList<>(byCategory.values()), "topSalons", top,
                "top1Share", AnalyticsBStats.rate(Math.round(max * 100), Math.round(total.doubleValue() * 100)),
                "arpu", map("series", arpuSeries, "current", live <= 0 ? null : Math.round(net / live * 100) / 100.0, "liveSalons", live));
    }

    private static void add(Map<String, Map<String, Object>> m, String label, String key, Map<String, Object> r) {
        Map<String, Object> e = m.computeIfAbsent(key, k -> map(label, k, "gmv", 0.0, "commission", 0.0, "salons", 0L, "n", 0L));
        e.put("gmv", money(d(e.get("gmv")) + d(r.get("gmv"))));
        e.put("salons", n(e.get("salons")) + n(r.get("salons")));
        e.put("n", n(e.get("n")) + n(r.get("n")));
    }

    private static void addCom(Map<String, Map<String, Object>> m, String label, String key, Map<String, Object> r) {
        Map<String, Object> e = m.computeIfAbsent(key, k -> map(label, k, "gmv", 0.0, "commission", 0.0, "salons", 0L, "n", 0L));
        e.put("commission", money(d(e.get("commission")) + d(r.get("com"))));
    }

    public Map<String, Object> unitEconomics(AnalyticsBCtx c) {
        String m1 = c.w().from().toString().substring(0, 7);
        String m2 = c.w().to().toString().substring(0, 7);
        List<Map<String, Object>> byKind = new ArrayList<>();
        BigDecimal total = BigDecimal.ZERO;
        BigDecimal acq = BigDecimal.ZERO;
        for (Map<String, Object> r : kit.rows("SELECT kind, COALESCE(SUM(amount), 0) AS amount FROM analytics_costs WHERE month >= ? AND month <= ? AND currency = 'AZN' GROUP BY 1 ORDER BY 1", m1, m2)) {
            BigDecimal a = (BigDecimal) r.get("amount");
            total = total.add(a);
            if ("ads".equals(r.get("kind")) || "outreach".equals(r.get("kind"))) acq = acq.add(a);
            byKind.add(map("kind", r.get("kind"), "amount", money(a)));
        }
        Long newSalons = kit.jdbc().queryForObject("SELECT COUNT(*) FROM businesses b WHERE b.approval_status = 'APPROVED' AND b.created_at >= ? AND b.created_at < ?" + realBiz("b"),
                Long.class, c.w().start(), c.w().end(), c.test());
        long ns = newSalons == null ? 0 : newSalons;
        Double cac = AnalyticsBStats.cac(acq, ns);
        long live = kit.liveSalons(c.test());
        double netPerDay = d(netComponents(c).get("net")) / Math.max(1, c.w().days());
        Double arpuMonthly = live <= 0 ? null : Math.round(netPerDay * 30.0 / live * 100) / 100.0;
        if (cac == null) c.note("CAC is null: no acquisition cost (ads, outreach) recorded for these months, or no salon approved in the window. Add costs with POST /analytics/v2/costs.");
        c.note("LTV/CAC needs churn history (subscription_events) and is not computed.");
        return map("costs", map("total", money(total), "byKind", byKind, "months", m1.equals(m2) ? m1 : m1 + ".." + m2), "newSalons", ns, "cac", cac,
                "paybackMonths", AnalyticsBStats.paybackMonths(cac, arpuMonthly), "ltvToCac", null, "arpu", arpuMonthly);
    }
}
