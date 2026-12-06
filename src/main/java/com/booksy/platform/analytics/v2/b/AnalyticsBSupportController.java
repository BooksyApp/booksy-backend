package com.booksy.platform.analytics.v2.b;

import java.util.Map;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Support and operations analytics (FULL admins only: /analytics/** in AdminAccess). */
@RestController
@RequestMapping("/api/admin/analytics/v2/support")
@PreAuthorize("hasRole('ADMIN')")
public class AnalyticsBSupportController {

    private final AnalyticsBKit kit;
    private final AnalyticsBSupportService svc;

    public AnalyticsBSupportController(AnalyticsBKit kit, AnalyticsBSupportService svc) {
        this.kit = kit;
        this.svc = svc;
    }

    @GetMapping("/summary")
    public Map<String, Object> summary(AnalyticsBQuery q) {
        return kit.respond("support.summary", q, AnalyticsBDefs.SUPPORT, svc::summary);
    }

    @GetMapping("/tickets")
    public Map<String, Object> tickets(AnalyticsBQuery q) {
        return kit.respond("support.tickets", q, AnalyticsBDefs.SUPPORT, svc::ticketsPanel);
    }

    @GetMapping("/response-times")
    public Map<String, Object> responseTimes(AnalyticsBQuery q) {
        return kit.respond("support.response-times", q, AnalyticsBDefs.SUPPORT, svc::responseTimes);
    }

    @GetMapping("/sla")
    public Map<String, Object> sla(AnalyticsBQuery q) {
        return kit.respond("support.sla", q, AnalyticsBDefs.SUPPORT, svc::sla);
    }

    @GetMapping("/backlog")
    public Map<String, Object> backlog(AnalyticsBQuery q) {
        return kit.respond("support.backlog", q, AnalyticsBDefs.SUPPORT, svc::backlog);
    }

    @GetMapping("/per-bookings")
    public Map<String, Object> perBookings(AnalyticsBQuery q) {
        return kit.respond("support.per-bookings", q, AnalyticsBDefs.SUPPORT + " Tickets per 100 non-cancelled bookings created in the same window.", svc::perBookings);
    }

    @GetMapping("/inbox")
    public Map<String, Object> inbox(AnalyticsBQuery q) {
        return kit.respond("support.inbox", q, AnalyticsBDefs.INBOX, svc::inbox);
    }

    @GetMapping("/onboarding-queue")
    public Map<String, Object> onboardingQueue(AnalyticsBQuery q) {
        return kit.respond("support.onboarding-queue", q, "Assisted onboarding: invites that were created for a salon owner and not yet claimed. Claim rate = claimed / (claimed + still open, not revoked).", svc::onboardingQueue);
    }

    @GetMapping("/testers")
    public Map<String, Object> testers(AnalyticsBQuery q) {
        return kit.respond("support.testers", q, "Android tester requests (PENDING until added in Play Console).", svc::testers);
    }

    @GetMapping("/leads")
    public Map<String, Object> leads(AnalyticsBQuery q) {
        return kit.respond("support.leads", q, "Salon applications (salon_leads) created in the window; unhandled = still NEW after 24 h.", svc::leads);
    }

    @GetMapping("/queues")
    public Map<String, Object> queues(AnalyticsBQuery q) {
        return kit.respond("support.queues", q, "Send log of SMS/WhatsApp (message_outbox), ops alerts and open payment attempts.", svc::queues);
    }
}
