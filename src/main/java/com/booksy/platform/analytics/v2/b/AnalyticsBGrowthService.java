package com.booksy.platform.analytics.v2.b;

import static com.booksy.platform.analytics.v2.b.AnalyticsBKit.bucket;
import static com.booksy.platform.analytics.v2.b.AnalyticsBKit.d;
import static com.booksy.platform.analytics.v2.b.AnalyticsBKit.day;
import static com.booksy.platform.analytics.v2.b.AnalyticsBKit.map;
import static com.booksy.platform.analytics.v2.b.AnalyticsBKit.money;
import static com.booksy.platform.analytics.v2.b.AnalyticsBKit.n;
import static com.booksy.platform.analytics.v2.b.AnalyticsBKit.realBiz;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Service;

/** Marketing and growth panels (domain 8): campaigns, ads, referrals, redemption, consent, short links, pipeline, programs. */
@Service
public class AnalyticsBGrowthService {

    private final AnalyticsBKit kit;

    public AnalyticsBGrowthService(AnalyticsBKit kit) {
        this.kit = kit;
    }

    // ----- salon campaigns -----

    public Map<String, Object> campaigns(AnalyticsBCtx c) {
        var w = c.w();
        String rec = "FROM marketing_campaign_recipients r JOIN marketing_campaigns mc ON mc.id = r.campaign_id JOIN businesses b ON b.id = mc.business_id "
                + "WHERE COALESCE(r.sent_at, r.created_at) >= ? AND COALESCE(r.sent_at, r.created_at) < ?" + realBiz("b");
        Object[] a = {w.start(), w.end(), c.test()};
        Map<String, Object> r = kit.jdbc().queryForMap("SELECT COUNT(DISTINCT r.campaign_id) AS campaigns, COUNT(*) AS recipients, "
                + "COUNT(*) FILTER (WHERE r.status = 'SENT') AS sent, COUNT(*) FILTER (WHERE r.status = 'FAILED') AS failed, "
                + "COUNT(*) FILTER (WHERE r.status = 'SENT' AND r.click_count > 0) AS clicked, "
                + "COUNT(*) FILTER (WHERE r.status = 'SENT' AND r.email IS NOT NULL AND r.email <> '') AS with_email, "
                + "COUNT(*) FILTER (WHERE r.status = 'SENT' AND r.email IS NOT NULL AND r.email <> '' AND EXISTS (SELECT 1 FROM appointments ap "
                + "   WHERE ap.business_id = mc.business_id AND lower(ap.client_email) = lower(r.email) AND ap.status <> 'CANCELLED' "
                + "   AND ap.created_at >= r.sent_at AND ap.created_at < r.sent_at + interval '7 days')) AS booked " + rec, a);
        long sent = n(r.get("sent"));
        List<Map<String, Object>> series = kit.series(c, "SELECT " + bucket(day("COALESCE(r.sent_at, r.created_at)"), c.grain()) + " AS t, COUNT(*) FILTER (WHERE r.status = 'SENT') AS v " + rec + " GROUP BY 1", a, "v");
        String auto = "FROM marketing_automation_sends s JOIN businesses b ON b.id = s.business_id WHERE s.created_at >= ? AND s.created_at < ?" + realBiz("b");
        List<Map<String, Object>> byKind = kit.keyCounts("SELECT s.kind AS k, COUNT(*) AS c " + auto + " GROUP BY 1 ORDER BY 2 DESC", a);
        long autoTotal = 0;
        for (Map<String, Object> m : byKind) autoTotal += n(m.get("count"));
        c.note("Open and bounce rates need e-mail provider webhooks and are not available; clicks are counted on tracked links.");
        return map("campaigns", map("count", n(r.get("campaigns")), "sent", sent, "recipients", n(r.get("recipients")), "failed", n(r.get("failed")), "clicked", n(r.get("clicked")),
                        "ctr", AnalyticsBStats.rate(n(r.get("clicked")), sent), "series", series),
                "automation", map("total", autoTotal, "byKind", byKind,
                        "series", kit.series(c, "SELECT " + bucket(day("s.created_at"), c.grain()) + " AS t, COUNT(*) AS v " + auto + " GROUP BY 1", a, "v")),
                "bookedWithin7d", AnalyticsBStats.rate(n(r.get("booked")), n(r.get("with_email"))));
    }

    // ----- salon promotions (ads) -----

    public Map<String, Object> promotions(AnalyticsBCtx c) {
        var w = c.w();
        String ps = "FROM promotion_stats ps JOIN salon_promotions sp ON sp.id = ps.promotion_id JOIN businesses b ON b.id = sp.business_id WHERE ps.on_date >= ? AND ps.on_date <= ?" + realBiz("b");
        Object[] a = {java.sql.Date.valueOf(w.from()), java.sql.Date.valueOf(w.to()), c.test()};
        Map<String, Object> r = kit.jdbc().queryForMap("SELECT COALESCE(SUM(ps.impressions), 0) AS imp, COALESCE(SUM(ps.clicks), 0) AS clk, COALESCE(SUM(ps.flagged_clicks), 0) AS flg " + ps, a);
        List<Map<String, Object>> series = kit.series(c, "SELECT " + bucket("ps.on_date", c.grain()) + " AS t, COALESCE(SUM(ps.clicks), 0) AS v, COALESCE(SUM(ps.impressions), 0) AS impressions " + ps + " GROUP BY 1", a, "v", "impressions");
        for (Map<String, Object> row : series) {
            row.put("clicks", row.get("v"));
            long imp = n(row.get("impressions"));
            row.put("ctr", imp <= 0 ? null : AnalyticsBStats.pct(n(row.get("v")), imp));
        }
        List<Map<String, Object>> bySource = new ArrayList<>();
        for (Map<String, Object> x : kit.rows("SELECT sp.source, COUNT(*) AS cnt, COALESCE(SUM(sp.amount), 0) AS amount FROM salon_promotions sp JOIN businesses b ON b.id = sp.business_id "
                + "WHERE sp.created_at >= ? AND sp.created_at < ?" + realBiz("b") + " GROUP BY 1 ORDER BY 2 DESC", w.start(), w.end(), c.test())) {
            bySource.add(map("source", x.get("source"), "count", n(x.get("cnt")), "amount", money(x.get("amount"))));
        }
        Map<String, Object> bk = kit.jdbc().queryForMap("SELECT COUNT(*) AS cnt, COALESCE(SUM(ap.price), 0) AS value FROM promotion_attributions pa JOIN appointments ap ON ap.id = pa.booking_id "
                + "JOIN businesses b ON b.id = pa.business_id WHERE pa.created_at >= ? AND pa.created_at < ?" + realBiz("b"), w.start(), w.end(), c.test());
        long imp = n(r.get("imp"));
        long clk = n(r.get("clk"));
        return map("impressions", imp, "clicks", clk, "ctr", AnalyticsBStats.rate(clk, imp), "flaggedClicks", n(r.get("flg")), "flaggedShare", AnalyticsBStats.rate(n(r.get("flg")), clk),
                "series", series, "bySource", bySource, "bookings", map("count", n(bk.get("cnt")), "value", money(bk.get("value"))));
    }

    // ----- referrals -----

    public Map<String, Object> referrals(AnalyticsBCtx c) {
        var w = c.w();
        String base = "FROM platform_referrals pr JOIN users ru ON ru.id = pr.referrer_user_id WHERE pr.created_at >= ? AND pr.created_at < ? AND (? OR NOT COALESCE(ru.is_test, FALSE))";
        Object[] a = {w.start(), w.end(), c.test()};
        Map<String, Object> r = kit.jdbc().queryForMap("SELECT COUNT(*) AS created, COUNT(*) FILTER (WHERE pr.status = 'QUALIFIED') AS qualified, COUNT(DISTINCT pr.referrer_user_id) AS referrers " + base, a);
        List<Double> per = new ArrayList<>();
        for (Map<String, Object> x : kit.rows("SELECT COUNT(*) AS cnt " + base + " GROUP BY pr.referrer_user_id", a)) per.add((double) n(x.get("cnt")));
        List<Map<String, Object>> byType = new ArrayList<>();
        for (Map<String, Object> x : kit.rows("SELECT pr.type, COUNT(*) AS created, COUNT(*) FILTER (WHERE pr.status = 'QUALIFIED') AS qualified " + base + " GROUP BY 1 ORDER BY 1", a)) {
            byType.add(map("type", x.get("type"), "created", n(x.get("created")), "qualified", n(x.get("qualified"))));
        }
        List<Map<String, Object>> top = new ArrayList<>();
        for (Map<String, Object> x : kit.rows("SELECT ru.public_id, COUNT(*) AS cnt " + base + " GROUP BY ru.id ORDER BY 2 DESC LIMIT 10", a)) {
            top.add(map("referrerId", String.valueOf(x.get("public_id")), "count", n(x.get("cnt"))));
        }
        List<Map<String, Object>> series = kit.series(c, "SELECT " + bucket(day("pr.created_at"), c.grain()) + " AS t, COUNT(*) AS created, COUNT(*) FILTER (WHERE pr.status = 'QUALIFIED') AS qualified " + base + " GROUP BY 1", a, "created", "qualified");
        java.math.BigDecimal reward = kit.jdbc().queryForObject("SELECT COALESCE(SUM(COALESCE(u.reward_amount, 0) + COALESCE(u.new_user_reward, 0)), 0) FROM referral_usages u WHERE u.rewarded_at >= ? AND u.rewarded_at < ?",
                java.math.BigDecimal.class, w.start(), w.end());
        long created = n(r.get("created"));
        long qualified = n(r.get("qualified"));
        long referrers = n(r.get("referrers"));
        c.note("K-factor here = qualified referrals per referrer; invites sent and share clicks are not tracked, so the true viral coefficient is not measurable yet.");
        return map("created", created, "qualified", qualified, "conversion", AnalyticsBStats.rate(qualified, created),
                "perReferrer", map("avg", AnalyticsBStats.mean(per), "median", AnalyticsBStats.median(per), "referrers", referrers),
                "kFactor", AnalyticsBStats.kFactor(qualified, referrers), "byType", byType, "topReferrers", top, "rewardCost", money(reward), "series", series);
    }

    // ----- promo codes, gift cards, loyalty -----

    public Map<String, Object> redemption(AnalyticsBCtx c) {
        var w = c.w();
        Map<String, Object> pc = kit.jdbc().queryForMap("SELECT COUNT(*) FILTER (WHERE p.active) AS active, COALESCE(SUM(p.uses), 0) AS uses FROM promo_codes p JOIN businesses b ON b.id = p.business_id WHERE TRUE" + realBiz("b"), c.test());
        List<Map<String, Object>> list = new ArrayList<>();
        for (Map<String, Object> x : kit.rows("SELECT p.code, p.uses, p.max_uses FROM promo_codes p JOIN businesses b ON b.id = p.business_id WHERE p.uses > 0" + realBiz("b") + " ORDER BY p.uses DESC LIMIT 20", c.test())) {
            Object max = x.get("max_uses");
            list.add(map("code", x.get("code"), "uses", n(x.get("uses")), "maxUses", max == null ? null : n(max),
                    "usage", max == null || n(max) <= 0 ? AnalyticsBStats.rate(0, 0) : AnalyticsBStats.rate(n(x.get("uses")), n(max))));
        }
        Map<String, Object> gc = kit.jdbc().queryForMap("SELECT COALESCE(SUM(g.initial_amount) FILTER (WHERE g.created_at >= ? AND g.created_at < ?), 0) AS issued, "
                + "COALESCE(SUM(g.initial_amount - g.balance), 0) AS redeemed, COALESCE(SUM(g.balance) FILTER (WHERE g.status = 'ACTIVE'), 0) AS outstanding, COUNT(*) AS cnt "
                + "FROM gift_cards g JOIN businesses b ON b.id = g.business_id WHERE TRUE" + realBiz("b"), w.start(), w.end(), c.test());
        Map<String, Object> ly = kit.jdbc().queryForMap("SELECT COALESCE(SUM(l.delta) FILTER (WHERE l.delta > 0), 0) AS earned, COALESCE(-SUM(l.delta) FILTER (WHERE l.delta < 0), 0) AS burned "
                + "FROM loyalty_ledger l JOIN loyalty_accounts a ON a.id = l.account_id JOIN businesses b ON b.id = a.business_id WHERE l.created_at >= ? AND l.created_at < ?" + realBiz("b"), w.start(), w.end(), c.test());
        Map<String, Object> la = kit.jdbc().queryForMap("SELECT COUNT(*) AS accounts, COALESCE(SUM(a.rewards_used), 0) AS used FROM loyalty_accounts a JOIN businesses b ON b.id = a.business_id WHERE TRUE" + realBiz("b"), c.test());
        List<Map<String, Object>> series = kit.series(c, "SELECT " + bucket(day("l.created_at"), c.grain()) + " AS t, COALESCE(SUM(l.delta) FILTER (WHERE l.delta > 0), 0) AS earned, COALESCE(-SUM(l.delta) FILTER (WHERE l.delta < 0), 0) AS burned "
                + "FROM loyalty_ledger l JOIN loyalty_accounts a ON a.id = l.account_id JOIN businesses b ON b.id = a.business_id WHERE l.created_at >= ? AND l.created_at < ?" + realBiz("b") + " GROUP BY 1",
                new Object[] {w.start(), w.end(), c.test()}, "earned", "burned");
        return map("promoCodes", map("active", n(pc.get("active")), "uses", n(pc.get("uses")), "list", list),
                "giftCards", map("issuedValue", money(gc.get("issued")), "redeemedValue", money(gc.get("redeemed")), "outstanding", money(gc.get("outstanding")), "count", n(gc.get("cnt"))),
                "loyalty", map("accounts", n(la.get("accounts")), "pointsEarned", n(ly.get("earned")), "pointsBurned", n(ly.get("burned")), "rewardsUsed", n(la.get("used")), "series", series));
    }

    // ----- consent, short links -----

    public Map<String, Object> consent(AnalyticsBCtx c) {
        var w = c.w();
        Long sms = kit.jdbc().queryForObject("SELECT COUNT(*) FROM sms_opt_outs WHERE created_at >= ? AND created_at < ?", Long.class, w.start(), w.end());
        Long rev = kit.jdbc().queryForObject("SELECT COUNT(*) FROM consent_log WHERE granted = FALSE AND created_at >= ? AND created_at < ?", Long.class, w.start(), w.end());
        Map<String, Object> ob = kit.jdbc().queryForMap("SELECT COUNT(*) FILTER (WHERE status = 'SENT') AS sent, COUNT(*) FILTER (WHERE status = 'FAILED') AS failed FROM message_outbox WHERE created_at >= ? AND created_at < ?", w.start(), w.end());
        c.note("There is no admin broadcast history table yet: broadcasts are not listed separately; message_outbox counts SMS/WhatsApp sends of all kinds.");
        return map("smsOptOuts", sms == null ? 0 : sms, "consentRevocations", rev == null ? 0 : rev,
                "series", kit.series(c, "SELECT " + bucket(day("created_at"), c.grain()) + " AS t, COUNT(*) AS v FROM consent_log WHERE granted = FALSE AND created_at >= ? AND created_at < ? GROUP BY 1", new Object[] {w.start(), w.end()}, "v"),
                "outbox", map("sent", n(ob.get("sent")), "failed", n(ob.get("failed")),
                        "byChannel", kit.keyCounts("SELECT channel AS k, COUNT(*) AS c FROM message_outbox WHERE created_at >= ? AND created_at < ? GROUP BY 1 ORDER BY 2 DESC", w.start(), w.end())));
    }

    public Map<String, Object> shortLinks(AnalyticsBCtx c) {
        var w = c.w();
        String cl = "FROM short_link_clicks k WHERE k.at >= ? AND k.at < ? AND (? OR COALESCE(k.origin, '') <> 'TEST')";
        Object[] a = {w.start(), w.end(), c.test()};
        List<Map<String, Object>> series = kit.series(c, "SELECT " + bucket(day("k.at"), c.grain()) + " AS t, COUNT(*) AS v " + cl + " GROUP BY 1", a, "v");
        long total = 0;
        for (Map<String, Object> s : series) total += n(s.get("v"));
        List<Map<String, Object>> links = new ArrayList<>();
        for (Map<String, Object> x : kit.rows("SELECT k.code, MAX(l.label) AS label, COUNT(*) AS cnt " + cl.replace("FROM short_link_clicks k", "FROM short_link_clicks k LEFT JOIN short_links l ON l.code = k.code")
                + " GROUP BY k.code ORDER BY 3 DESC LIMIT 20", a)) {
            links.add(map("code", x.get("code"), "label", x.get("label"), "clicks", n(x.get("cnt"))));
        }
        return map("clicks", total, "series", series, "links", links,
                "byDevice", kit.keyCounts("SELECT COALESCE(k.device, '?') AS k, COUNT(*) AS c " + cl + " GROUP BY 1 ORDER BY 2 DESC", a),
                "byOrigin", kit.keyCounts("SELECT COALESCE(k.origin, '?') AS k, COUNT(*) AS c " + cl + " GROUP BY 1 ORDER BY 2 DESC", a));
    }

    // ----- pipeline, programs -----

    public Map<String, Object> pipeline(AnalyticsBCtx c) {
        var w = c.w();
        List<Map<String, Object>> stages = new ArrayList<>();
        for (String s : new String[] {"TARGET", "WRITTEN", "REPLIED", "AGREED", "SETTING_UP", "LIVE", "LOST"}) {
            Long cnt = kit.jdbc().queryForObject("SELECT COUNT(*) FROM pipeline_leads WHERE stage = ?", Long.class, s);
            stages.add(map("stage", s, "count", cnt == null ? 0 : cnt));
        }
        List<Map<String, Object>> byChannel = conv("channel");
        List<Map<String, Object>> byDistrict = conv("district");
        List<Map<String, Object>> created = kit.series(c, "SELECT " + bucket(day("created_at"), c.grain()) + " AS t, COUNT(*) AS v FROM pipeline_leads WHERE created_at >= ? AND created_at < ? GROUP BY 1",
                new Object[] {w.start(), w.end()}, "v");
        List<Map<String, Object>> outreach = kit.series(c, "SELECT " + bucket(day("at"), c.grain()) + " AS t, COUNT(DISTINCT lead_id) FILTER (WHERE kind = 'MESSAGE_SENT') AS contacted, "
                + "COUNT(DISTINCT lead_id) FILTER (WHERE kind = 'REPLY') AS replied FROM pipeline_events WHERE at >= ? AND at < ? AND kind IN ('MESSAGE_SENT', 'REPLY') GROUP BY 1",
                new Object[] {w.start(), w.end()}, "contacted", "replied");
        Map<String, Object> or = kit.jdbc().queryForMap("SELECT COUNT(DISTINCT lead_id) FILTER (WHERE kind = 'MESSAGE_SENT') AS contacted, COUNT(DISTINCT lead_id) FILTER (WHERE kind = 'REPLY') AS replied "
                + "FROM pipeline_events WHERE at >= ? AND at < ?", w.start(), w.end());
        List<Double> days = new ArrayList<>();
        for (Map<String, Object> x : kit.rows("SELECT EXTRACT(EPOCH FROM (MIN(e.at) - l.created_at)) / 86400.0 AS dd FROM pipeline_leads l JOIN pipeline_events e ON e.lead_id = l.id AND e.kind = 'STAGE' AND e.text LIKE '%->LIVE' "
                + "WHERE l.stage = 'LIVE' GROUP BY l.id, l.created_at")) {
            days.add(Math.max(0, d(x.get("dd"))));
        }
        Long overdue = kit.jdbc().queryForObject("SELECT COUNT(*) FROM pipeline_leads WHERE next_step_at < now() AND stage NOT IN ('LIVE', 'LOST')", Long.class);
        long contacted = n(or.get("contacted"));
        long replied = n(or.get("replied"));
        return map("stages", stages, "byChannel", byChannel, "byDistrict", byDistrict, "created", created,
                "outreach", map("series", outreach, "contacted", contacted, "replied", replied, "replyRate", AnalyticsBStats.rate(Math.min(replied, contacted), contacted)),
                "leadToLiveDays", map("median", AnalyticsBStats.median(days), "n", days.size()), "overdueFollowUps", overdue == null ? 0 : overdue);
    }

    private List<Map<String, Object>> conv(String col) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> x : kit.rows("SELECT COALESCE(NULLIF(btrim(" + col + "), ''), '?') AS k, COUNT(*) AS leads, COUNT(*) FILTER (WHERE stage = 'LIVE') AS live FROM pipeline_leads GROUP BY 1 ORDER BY 2 DESC LIMIT 30")) {
            out.add(map(col, x.get("k"), "leads", n(x.get("leads")), "live", n(x.get("live")), "rate", AnalyticsBStats.rate(n(x.get("live")), n(x.get("leads")))));
        }
        return out;
    }

    public Map<String, Object> programs(AnalyticsBCtx c) {
        Map<String, Object> r = kit.jdbc().queryForMap("SELECT COUNT(*) FILTER (WHERE b.ilk100_seat IS NOT NULL) AS taken, COUNT(*) FILTER (WHERE b.ilk100_seat IS NOT NULL AND b.ilk100_seat <= 20) AS taken20 "
                + "FROM businesses b WHERE TRUE" + realBiz("b"), c.test());
        return map("ilk20", map("taken", n(r.get("taken20")), "total", 20), "ilk100", map("taken", n(r.get("taken")), "total", 100,
                "byStatus", kit.keyCounts("SELECT b.ilk100_status AS k, COUNT(*) AS c FROM businesses b WHERE b.ilk100_seat IS NOT NULL" + realBiz("b") + " GROUP BY 1 ORDER BY 2 DESC", c.test())));
    }
}
