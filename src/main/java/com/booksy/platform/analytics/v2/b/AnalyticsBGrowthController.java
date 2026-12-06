package com.booksy.platform.analytics.v2.b;

import java.util.Map;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Marketing and growth analytics (FULL admins only: /analytics/** in AdminAccess). */
@RestController
@RequestMapping("/api/admin/analytics/v2/growth")
@PreAuthorize("hasRole('ADMIN')")
public class AnalyticsBGrowthController {

    private final AnalyticsBKit kit;
    private final AnalyticsBGrowthService svc;

    public AnalyticsBGrowthController(AnalyticsBKit kit, AnalyticsBGrowthService svc) {
        this.kit = kit;
        this.svc = svc;
    }

    @GetMapping("/campaigns")
    public Map<String, Object> campaigns(AnalyticsBQuery q) {
        return kit.respond("growth.campaigns", q, AnalyticsBDefs.GROWTH + " CTR = recipients with a tracked click / recipients sent; booked within 7 days = recipient e-mail booked the same salon within 7 days after the send (approximation).", svc::campaigns);
    }

    @GetMapping("/promotions")
    public Map<String, Object> promotions(AnalyticsBQuery q) {
        return kit.respond("growth.promotions", q, AnalyticsBDefs.GROWTH + " CTR = clicks / impressions of salon promotions; flagged = clicks marked invalid.", svc::promotions);
    }

    @GetMapping("/referrals")
    public Map<String, Object> referrals(AnalyticsBQuery q) {
        return kit.respond("growth.referrals", q, AnalyticsBDefs.GROWTH + " Referrals created in the window; conversion = qualified / created; K-factor = qualified referrals per referrer who referred at least one person.", svc::referrals);
    }

    @GetMapping("/redemption")
    public Map<String, Object> redemption(AnalyticsBQuery q) {
        return kit.respond("growth.redemption", q, AnalyticsBDefs.GROWTH + " Promo codes, gift cards and loyalty points of real salons.", svc::redemption);
    }

    @GetMapping("/consent")
    public Map<String, Object> consent(AnalyticsBQuery q) {
        return kit.respond("growth.consent", q, AnalyticsBDefs.GROWTH + " Unsubscribes = SMS opt-outs and consent revocations in the window.", svc::consent);
    }

    @GetMapping("/short-links")
    public Map<String, Object> shortLinks(AnalyticsBQuery q) {
        return kit.respond("growth.short-links", q, "Short link clicks of the window (test origin excluded unless includeTest).", svc::shortLinks);
    }

    @GetMapping("/pipeline")
    public Map<String, Object> pipeline(AnalyticsBQuery q) {
        return kit.respond("growth.pipeline", q, "Salon pipeline (our own lead list): stage counts now, conversion = LIVE leads / leads, outreach = distinct leads messaged / replied per period.", svc::pipeline);
    }

    @GetMapping("/programs")
    public Map<String, Object> programs(AnalyticsBQuery q) {
        return kit.respond("growth.programs", q, "Ilk 20 / Ilk 100 programme seats taken (businesses.ilk100_seat)." , svc::programs);
    }
}
