package com.booksy.business.service;

import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.booksy.notification.api.PlatformMessageApi;

/**
 * LR-16: the salon owner hears from booqi twice at most. A welcome right after sign-up (the
 * link into the panel and what is still missing), and, if customers still cannot book the
 * salon 72 hours later, one reminder. Each email is claimed with a conditional UPDATE before
 * it is sent, so re-runs, restarts and a second app instance during a deploy swap never send
 * either one twice. Salons that existed before this shipped are left alone: V139 marked both
 * emails as sent for every salon present at that moment, so the sweep (IS NULL only) picks
 * up just the salons created afterwards. On top of that only a salon created in the last two
 * days gets a welcome, and only a salon that got the welcome gets the reminder.
 */
@Component
public class SalonOnboardingEmails {

    private static final Logger log = LoggerFactory.getLogger(SalonOnboardingEmails.class);

    private final JdbcTemplate jdbc;
    private final BusinessService businesses;
    private final PlatformMessageApi messages;

    public SalonOnboardingEmails(JdbcTemplate jdbc, BusinessService businesses, PlatformMessageApi messages) {
        this.jdbc = jdbc;
        this.businesses = businesses;
        this.messages = messages;
    }

    @Scheduled(fixedDelayString = "${onboarding.email-sweep-ms:300000}", initialDelay = 90000)
    @net.javacrumbs.shedlock.spring.annotation.SchedulerLock(name = "salonOnboardingEmails", lockAtMostFor = "PT10M", lockAtLeastFor = "PT2M")
    public void sweep() {
        try {
            sendWelcomes();
            sendReminders();
        } catch (RuntimeException e) {
            log.warn("Salon onboarding email sweep failed: {}", e.toString());
        }
    }

    void sendWelcomes() {
        List<Long> ids = jdbc.queryForList(
                "UPDATE businesses SET onboarding_welcome_sent_at = NOW() WHERE id IN ("
                        + " SELECT id FROM businesses WHERE onboarding_welcome_sent_at IS NULL"
                        + " AND suspended_at IS NULL AND approval_status = 'APPROVED' AND created_at > NOW() - INTERVAL '2 days'"
                        + " ORDER BY id LIMIT 50) AND onboarding_welcome_sent_at IS NULL RETURNING id",
                Long.class);
        for (Long id : ids) send(id, false);
    }

    void sendReminders() {
        List<Long> candidates = jdbc.queryForList(
                "SELECT id FROM businesses WHERE onboarding_welcome_sent_at IS NOT NULL"
                        + " AND onboarding_reminder_sent_at IS NULL AND suspended_at IS NULL AND approval_status = 'APPROVED'"
                        + " AND created_at <= NOW() - INTERVAL '72 hours'"
                        + " AND created_at > NOW() - INTERVAL '14 days' ORDER BY id LIMIT 200",
                Long.class);
        for (Long id : candidates) {
            if (Boolean.TRUE.equals(businesses.readiness(id).get("bookable"))) continue;
            int claimed = jdbc.update("UPDATE businesses SET onboarding_reminder_sent_at = NOW() "
                    + "WHERE id = ? AND onboarding_reminder_sent_at IS NULL", id);
            if (claimed == 1) send(id, true);
        }
    }

    @SuppressWarnings("unchecked")
    private void send(long businessId, boolean reminder) {
        try {
            List<Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT b.name, u.email FROM businesses b JOIN users u ON u.id = b.owner_id WHERE b.id = ?",
                    businessId);
            if (rows.isEmpty()) return;
            String name = (String) rows.get(0).get("name");
            String email = (String) rows.get(0).get("email");
            List<String> missing = (List<String>) businesses.readiness(businessId).get("missing");
            boolean queued = messages.sendSalonOnboarding(email, businessId, name, reminder, missing);
            log.info("Salon onboarding {} for business {}: {}", reminder ? "reminder" : "welcome", businessId,
                    queued ? "queued" : "not deliverable");
        } catch (RuntimeException e) {
            log.warn("Salon onboarding {} for business {} failed: {}", reminder ? "reminder" : "welcome",
                    businessId, e.toString());
        }
    }
}
