package com.booksy.platform.analytics.v2.b;

import java.util.Map;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.booksy.platform.analytics.v2.V2Query;

/** Tech analytics (FULL admins only: /analytics/** in AdminAccess). */
@RestController
@RequestMapping("/api/admin/analytics/v2/tech")
@PreAuthorize("hasRole('ADMIN')")
public class AnalyticsBTechController {

    private final AnalyticsBKit kit;
    private final AnalyticsBTechService svc;

    public AnalyticsBTechController(AnalyticsBKit kit, AnalyticsBTechService svc) {
        this.kit = kit;
        this.svc = svc;
    }

    @GetMapping("/summary")
    public Map<String, Object> summary(V2Query q) {
        return kit.respond("tech.summary", q, AnalyticsBDefs.TECH, svc::summary);
    }

    @GetMapping("/delivery")
    public Map<String, Object> delivery(V2Query q) {
        return kit.respond("tech.delivery", q, AnalyticsBDefs.TECH + " Failure rate = failed / (sent + failed) per channel.", svc::delivery);
    }

    @GetMapping("/server-errors")
    public Map<String, Object> serverErrors(V2Query q) {
        return kit.respond("tech.server-errors", q, AnalyticsBDefs.TECH + " 5xx rate = audited requests with status >= 500 / audited requests.", svc::serverErrors);
    }

    @GetMapping("/data-volume")
    public Map<String, Object> dataVolume(V2Query q) {
        return kit.respond("tech.data-volume", q, "Table sizes from pg_class (estimates) and exact weekly row counts of the big log tables.", svc::dataVolume);
    }

    @GetMapping("/releases")
    public Map<String, Object> releases(V2Query q) {
        return kit.respond("tech.releases", q, "Backend build version and the release/link-health snapshot of the releases service (cached 5 minutes).", svc::releases);
    }

    @GetMapping("/jobs")
    public Map<String, Object> jobs(V2Query q) {
        return kit.respond("tech.jobs", q, "Scheduler locks (shedlock), oldest PENDING notification and idempotency keys of the window.", svc::jobs);
    }
}
