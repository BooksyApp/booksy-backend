package com.booksy.growth.service;

import java.util.List;
import java.util.Map;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import com.booksy.notification.api.PlatformMessageApi;

/**
 * Sends what a salon queued. Queueing wrote the recipient list and stopped there, so a
 * campaign said "Queued for N recipients" forever and nobody received anything.
 *
 * Every minute: take a batch of QUEUED recipients of campaigns that are due, re-check
 * consent (a client may have opted out since), send, and record SENT / FAILED / SKIPPED
 * per person. When none are left the campaign is SENT (or FAILED if nothing went out).
 * Rows are claimed with FOR UPDATE SKIP LOCKED, so two instances never send the same one.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class MarketingCampaignDispatcher {

    private static final int BATCH = 100;

    private final JdbcTemplate jdbc;
    private final PlatformMessageApi messages;
    private final TransactionTemplate tx;
    private final com.booksy.notification.api.MailBudgetApi budget;

    /** FG-B-07: adds the tracked link to each message; absent in tests that build the dispatcher by hand. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private CampaignLinks campaignLinks;

    @Value("${app.site-url:https://srv1946733.hstgr.cloud}")
    private String siteUrl;

    @Scheduled(fixedDelayString = "${marketing.dispatch.delay-ms:60000}", initialDelay = 30000)
    @net.javacrumbs.shedlock.spring.annotation.SchedulerLock(name = "marketingCampaignDispatch", lockAtMostFor = "PT10M", lockAtLeastFor = "PT30S")
    public void dispatch() {
        try {
            Integer sent;
            do {
                sent = tx.execute(s -> sendBatch());
            } while (sent != null && sent > 0);
            tx.executeWithoutResult(s -> closeFinished());
        } catch (Exception e) {
            log.error("Marketing dispatch failed: {}", e.toString());
        }
    }

    /**
     * One batch inside one transaction. Returns how many rows it handled.
     *
     * SMS is not limited here. Email is: a salon sends at most its daily cap, and all salons
     * together at most what is left of the marketing share of the platform's daily email
     * budget (transactional mail has priority). Rows over the limit stay QUEUED and go out
     * on a later day; the campaign stays QUEUED until nobody is left.
     */
    public int sendBatch() {
        int handled = process(fetch("c.channel = 'SMS'", BATCH));
        int global = Math.min(budget.marketingRemainingToday(), BATCH);
        if (global <= 0) return handled;
        int cap = budget.campaignCapPerSalonPerDay();
        List<Long> salons = jdbc.queryForList(
                "SELECT DISTINCT c.business_id FROM marketing_campaign_recipients r "
                + "JOIN marketing_campaigns c ON c.id = r.campaign_id "
                + "WHERE r.status = 'QUEUED' AND c.status = 'QUEUED' AND c.channel = 'EMAIL' "
                + "AND (c.scheduled_at IS NULL OR c.scheduled_at <= NOW())", Long.class);
        for (Long salon : salons) {
            if (global <= 0) break;
            Integer sentToday = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM marketing_campaign_recipients r JOIN marketing_campaigns c ON c.id = r.campaign_id "
                    + "WHERE c.business_id = ? AND c.channel = 'EMAIL' AND r.status = 'SENT' AND r.sent_at >= ?",
                    Integer.class, salon, java.time.LocalDate.now().atStartOfDay());
            int allowed = Math.min(global, cap - (sentToday == null ? 0 : sentToday));
            if (allowed <= 0) continue;
            int sent = process(fetch("c.channel = 'EMAIL' AND c.business_id = " + salon, allowed));
            handled += sent;
            global -= sent;
        }
        return handled;
    }

    private List<Map<String, Object>> fetch(String filter, int limit) {
        return jdbc.queryForList(
                "SELECT r.id, r.client_id, r.email, r.phone, c.channel, c.subject, c.body, b.name AS salon, b.id AS business_id, "
                + "(COALESCE(cl.allow_marketing_emails, FALSE) AND NOT EXISTS (SELECT 1 FROM customer_notification_prefs np "
                + "WHERE np.email = LOWER(r.email) AND np.type = 'SALON_NEWS' AND np.channel = 'email' AND NOT np.enabled)) AS email_ok, "
                + "(COALESCE(cl.allow_sms_notifications, FALSE) AND NOT EXISTS (SELECT 1 FROM customer_notification_prefs np "
                + "WHERE np.email = LOWER(r.email) AND np.type = 'SALON_NEWS' AND np.channel = 'sms' AND NOT np.enabled)) AS sms_ok "
                + "FROM marketing_campaign_recipients r "
                + "JOIN marketing_campaigns c ON c.id = r.campaign_id "
                + "JOIN businesses b ON b.id = c.business_id "
                + "LEFT JOIN clients cl ON cl.id = r.client_id "
                + "WHERE r.status = 'QUEUED' AND c.status = 'QUEUED' AND " + filter + " "
                + "AND (c.scheduled_at IS NULL OR c.scheduled_at <= NOW()) "
                + "ORDER BY r.id LIMIT " + limit + " FOR UPDATE OF r SKIP LOCKED");
    }

    private int process(List<Map<String, Object>> rows) {
        for (Map<String, Object> r : rows) {
            long id = ((Number) r.get("id")).longValue();
            boolean email = "EMAIL".equals(r.get("channel"));
            String link = campaignLinks == null ? "" : campaignLinks.url(id);
            String text = String.valueOf(r.get("body")) + (link.isEmpty() ? "" : "\n\n" + link);
            String status;
            String error = null;
            if (!Boolean.TRUE.equals(email ? r.get("email_ok") : r.get("sms_ok"))) {
                status = "SKIPPED";
                error = "Consent withdrawn before sending";
            } else if (email) {
                // The salon's words in booqi's layout; the footer says why and links the opt-out.
                boolean queued = messages.sendSalonCampaign(String.valueOf(r.get("email")),
                        r.get("business_id") instanceof Number n ? n.longValue() : null,
                        String.valueOf(r.get("salon")),
                        String.valueOf(r.get("subject") == null ? r.get("salon") : r.get("subject")),
                        text);
                status = queued ? "SENT" : "FAILED";
                if (!queued) error = "Email could not be queued";
            } else {
                String res = messages.sendCampaignSms(r.get("business_id") instanceof Number bn ? bn.longValue() : 0L,
                        String.valueOf(r.get("phone")), r.get("salon") + ": " + text + " Reply STOP to opt out.");
                switch (res) {
                    case "SENT" -> status = "SENT";
                    case "OPTED_OUT" -> { status = "SKIPPED"; error = "Replied STOP"; }
                    case "NO_BALANCE" -> { status = "FAILED"; error = "SMS message balance is too low"; }
                    case "INVALID_PHONE" -> { status = "FAILED"; error = "No usable phone number"; }
                    case "NOT_CONFIGURED" -> { status = "FAILED"; error = "SMS sending is not set up"; }
                    default -> { status = "FAILED"; error = "SMS could not be sent"; }
                }
            }
            jdbc.update("UPDATE marketing_campaign_recipients SET status = ?, error = ?, "
                    + "sent_at = CASE WHEN ? = 'SENT' THEN NOW() ELSE NULL END WHERE id = ?", status, error, status, id);
        }
        return rows.size();
    }

    /** Campaigns with nobody left to send to are finished. */
    public void closeFinished() {
        int done = jdbc.update(
                "UPDATE marketing_campaigns c SET "
                + "status = CASE WHEN EXISTS (SELECT 1 FROM marketing_campaign_recipients r "
                + "  WHERE r.campaign_id = c.id AND r.status = 'SENT') OR NOT EXISTS (SELECT 1 FROM marketing_campaign_recipients r "
                + "  WHERE r.campaign_id = c.id AND r.status = 'FAILED') THEN 'SENT' ELSE 'FAILED' END, "
                + "sent_at = NOW(), updated_at = NOW() "
                + "WHERE c.status = 'QUEUED' AND (c.scheduled_at IS NULL OR c.scheduled_at <= NOW()) "
                + "AND NOT EXISTS (SELECT 1 FROM marketing_campaign_recipients r "
                + "  WHERE r.campaign_id = c.id AND r.status = 'QUEUED')");
        if (done > 0) log.info("Marketing: {} campaign(s) finished", done);
    }
}
