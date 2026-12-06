package com.booksy.platform.analytics.v2.b;

import java.util.Map;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Revenue and finance analytics (FULL admins only: /analytics/** in AdminAccess). */
@RestController
@RequestMapping("/api/admin/analytics/v2")
@PreAuthorize("hasRole('ADMIN')")
public class AnalyticsBRevenueController {

    private final AnalyticsBKit kit;
    private final AnalyticsBRevenueService svc;
    private final AnalyticsBCostService costs;

    public AnalyticsBRevenueController(AnalyticsBKit kit, AnalyticsBRevenueService svc, AnalyticsBCostService costs) {
        this.kit = kit;
        this.svc = svc;
        this.costs = costs;
    }

    @GetMapping("/revenue/summary")
    public Map<String, Object> summary(AnalyticsBQuery q) {
        return kit.respond("rev.summary", q, AnalyticsBDefs.GMV + " " + AnalyticsBDefs.COMMISSION + " " + AnalyticsBDefs.MRR, svc::summary);
    }

    @GetMapping("/revenue/gmv")
    public Map<String, Object> gmv(AnalyticsBQuery q) {
        return kit.respond("rev.gmv", q, AnalyticsBDefs.GMV, svc::gmvPanel);
    }

    @GetMapping("/revenue/commission")
    public Map<String, Object> commission(AnalyticsBQuery q) {
        return kit.respond("rev.commission", q, AnalyticsBDefs.COMMISSION, svc::commissionPanel);
    }

    @GetMapping("/revenue/subscriptions")
    public Map<String, Object> subscriptions(AnalyticsBQuery q) {
        return kit.respond("rev.subs", q, AnalyticsBDefs.MRR, svc::subscriptions);
    }

    @GetMapping("/revenue/trial-conversion")
    public Map<String, Object> trialConversion(AnalyticsBQuery q) {
        return kit.respond("rev.trial", q, AnalyticsBDefs.TRIAL, svc::trialConversion);
    }

    @GetMapping("/revenue/dunning")
    public Map<String, Object> dunning(AnalyticsBQuery q) {
        return kit.respond("rev.dunning", q, AnalyticsBDefs.DUNNING, svc::dunning);
    }

    @GetMapping("/revenue/payables")
    public Map<String, Object> payables(AnalyticsBQuery q) {
        return kit.respond("rev.payables", q, AnalyticsBDefs.PAYABLES, svc::payables);
    }

    @GetMapping("/revenue/refunds")
    public Map<String, Object> refunds(AnalyticsBQuery q) {
        return kit.respond("rev.refunds", q, AnalyticsBDefs.REFUNDS, svc::refunds);
    }

    @GetMapping("/revenue/wallet")
    public Map<String, Object> wallet(AnalyticsBQuery q) {
        return kit.respond("rev.wallet", q, AnalyticsBDefs.WALLET, svc::wallet);
    }

    @GetMapping("/revenue/promo-cost")
    public Map<String, Object> promoCost(AnalyticsBQuery q) {
        return kit.respond("rev.promo", q, AnalyticsBDefs.PROMO, svc::promoCost);
    }

    @GetMapping("/revenue/net-revenue")
    public Map<String, Object> netRevenue(AnalyticsBQuery q) {
        return kit.respond("rev.net", q, AnalyticsBDefs.NET, svc::netRevenue);
    }

    @GetMapping("/revenue/breakdown")
    public Map<String, Object> breakdown(AnalyticsBQuery q) {
        return kit.respond("rev.breakdown", q, AnalyticsBDefs.BREAKDOWN, svc::breakdown);
    }

    @GetMapping("/revenue/unit-economics")
    public Map<String, Object> unitEconomics(AnalyticsBQuery q) {
        return kit.respond("rev.unit", q, AnalyticsBDefs.UNIT, svc::unitEconomics);
    }

    @GetMapping("/costs")
    public Map<String, Object> costs() {
        return costs.list();
    }

    /** Adds one manual cost row (audited as analytics.cost_added). */
    @PostMapping("/costs")
    public Map<String, Object> addCost(@RequestBody AnalyticsBCostService.NewCost body, Authentication auth) {
        return costs.add(body, auth == null || auth.getName() == null ? "unknown" : auth.getName());
    }
}
