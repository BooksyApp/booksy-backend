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

    @Value("${app.site-url:https://srv1946733.hstgr.cloud}")
    private String siteUrl;

    @Scheduled(fixedDelayString = "${marketing.dispatch.delay-ms:60000}", initialDelay = 30000)
    @net.javacrumbs.shedlock.spring.annotation.SchedulerLock(name = "marketingCampaignDispatch", lockAtMostFor = "PT10M", lockAtLeastFor = "PT30S")
    public void dispatch() {
        try {
            Integer sent;
            do {
                sent = tx.execute(s -> sendBatch());
            } while (sent != null && sent >= BATCH);
            tx.executeWithoutResult(s -> closeFinished());
        } catch (Exception e) {
            log.error("Marketing dispatch failed: {}", e.toString());
        }
    }

    /** One batch inside one transaction. Returns how many rows it handled. */
    int sendBatch() {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT r.id, r.client_id, r.email, r.phone, c.channel, c.subject, c.body, b.name AS salon, b.id AS business_id, "
                + "COALESCE(cl.allow_marketing_emails, FALSE) AS email_ok, "
                + "COALESCE(cl.allow_sms_notifications, FALSE) AS sms_ok "
                + "FROM marketing_campaign_recipients r "
                + "JOIN marketing_campaigns c ON c.id = r.campaign_id "
                + "JOIN businesses b ON b.id = c.business_id "
                + "LEFT JOIN clients cl ON cl.id = r.client_id "
                + "WHERE r.status = 'QUEUED' AND c.status = 'QUEUED' "
                + "AND (c.scheduled_at IS NULL OR c.scheduled_at <= NOW()) "
                + "ORDER BY r.id LIMIT " + BATCH + " FOR UPDATE OF r SKIP LOCKED");
        for (Map<String, Object> r : rows) {
            long id = ((Number) r.get("id")).longValue();
            boolean email = "EMAIL".equals(r.get("channel"));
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
                        String.valueOf(r.get("body")));
                status = queued ? "SENT" : "FAILED";
                if (!queued) error = "Email could not be queued";
            } else {
                boolean ok = messages.sendSms(String.valueOf(r.get("phone")),
                        r.get("salon") + ": " + r.get("body") + " Reply STOP to opt out.");
                status = ok ? "SENT" : "FAILED";
                if (!ok) error = "SMS sending is not set up";
            }
            jdbc.update("UPDATE marketing_campaign_recipients SET status = ?, error = ? WHERE id = ?", status, error, id);
        }
        return rows.size();
    }

    /** Campaigns with nobody left to send to are finished. */
    void closeFinished() {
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
