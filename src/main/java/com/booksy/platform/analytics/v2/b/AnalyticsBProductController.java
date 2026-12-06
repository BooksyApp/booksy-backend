package com.booksy.platform.analytics.v2.b;

import java.util.Map;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Product and search analytics (FULL admins only: /analytics/** in AdminAccess). */
@RestController
@RequestMapping("/api/admin/analytics/v2/product")
@PreAuthorize("hasRole('ADMIN')")
public class AnalyticsBProductController {

    private final AnalyticsBKit kit;
    private final AnalyticsBProductService svc;

    public AnalyticsBProductController(AnalyticsBKit kit, AnalyticsBProductService svc) {
        this.kit = kit;
        this.svc = svc;
    }

    @GetMapping("/searches")
    public Map<String, Object> searches(AnalyticsBQuery q) {
        return kit.respond("product.searches", q, AnalyticsBDefs.PRODUCT + " No-result = a search that returned 0 salons; search_log keeps 30 days.", svc::searches);
    }

    @GetMapping("/funnel")
    public Map<String, Object> funnel(AnalyticsBQuery q) {
        return kit.respond("product.funnel", q, AnalyticsBDefs.PRODUCT + " Sessions that fired each step on the customer web (distinct session_id); real traffic only.", svc::funnel);
    }

    @GetMapping("/sessions")
    public Map<String, Object> sessions(AnalyticsBQuery q) {
        return kit.respond("product.sessions", q, AnalyticsBDefs.PRODUCT + " Depth = page events (landing, search, salon) per session; bounce = a session with one event.", svc::sessions);
    }

    @GetMapping("/feature-usage")
    public Map<String, Object> featureUsage(AnalyticsBQuery q) {
        return kit.respond("product.feature-usage", q, AnalyticsBDefs.PRODUCT, svc::featureUsage);
    }

    @GetMapping("/notifications")
    public Map<String, Object> notifications(AnalyticsBQuery q) {
        return kit.respond("product.notifications", q, AnalyticsBDefs.PRODUCT + " Delivery rate = sent / (sent + failed); skipped and pending are not attempts.", svc::notifications);
    }

    @GetMapping("/versions")
    public Map<String, Object> versions(AnalyticsBQuery q) {
        return kit.respond("product.versions", q, "App versions seen in funnel events in the last 7 days: devices per version; outdated = devices not on the newest seen version.", svc::versions);
    }

    @GetMapping("/adoption")
    public Map<String, Object> adoption(AnalyticsBQuery q) {
        return kit.respond("product.adoption", q, AnalyticsBDefs.PRODUCT, svc::adoption);
    }
}
