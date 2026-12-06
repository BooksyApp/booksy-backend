package com.booksy.platform.analytics.v2.b;

import java.util.Map;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Quality and trust analytics (FULL admins only: /analytics/** in AdminAccess). */
@RestController
@RequestMapping("/api/admin/analytics/v2/trust")
@PreAuthorize("hasRole('ADMIN')")
public class AnalyticsBTrustController {

    private final AnalyticsBKit kit;
    private final AnalyticsBTrustService svc;

    public AnalyticsBTrustController(AnalyticsBKit kit, AnalyticsBTrustService svc) {
        this.kit = kit;
        this.svc = svc;
    }

    @GetMapping("/summary")
    public Map<String, Object> summary(AnalyticsBQuery q) {
        return kit.respond("trust.summary", q, AnalyticsBDefs.RATINGS + " " + AnalyticsBDefs.MODERATION, svc::summary);
    }

    @GetMapping("/ratings")
    public Map<String, Object> ratings(AnalyticsBQuery q) {
        return kit.respond("trust.ratings", q, AnalyticsBDefs.RATINGS, svc::ratings);
    }

    @GetMapping("/replies")
    public Map<String, Object> replies(AnalyticsBQuery q) {
        return kit.respond("trust.replies", q, AnalyticsBDefs.REPLIES, svc::replies);
    }

    @GetMapping("/moderation-sla")
    public Map<String, Object> moderationSla(AnalyticsBQuery q) {
        return kit.respond("trust.sla", q, AnalyticsBDefs.MODERATION, svc::moderationSla);
    }

    @GetMapping("/blocks")
    public Map<String, Object> blocks(AnalyticsBQuery q) {
        return kit.respond("trust.blocks", q, AnalyticsBDefs.BLOCKS, svc::blocks);
    }

    @GetMapping("/risk")
    public Map<String, Object> risk(AnalyticsBQuery q) {
        return kit.respond("trust.risk", q, AnalyticsBDefs.RISK, svc::risk);
    }

    @GetMapping("/security")
    public Map<String, Object> security(AnalyticsBQuery q) {
        return kit.respond("trust.security", q, AnalyticsBDefs.SECURITY, svc::security);
    }

    @GetMapping("/risk-customers")
    public Map<String, Object> riskCustomers(AnalyticsBQuery q) {
        return kit.respond("trust.riskcust", q, AnalyticsBDefs.RISK_CUSTOMERS, svc::riskCustomers);
    }
}
