package com.booksy.growth.lead;

import java.util.Locale;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.MessageSource;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;


/**
 * Lead emails through the platform-message contract (shared layout and log). Async, and a failure is
 * logged, never thrown. Texts live in messages_*.properties under {@code lead.*}.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class SalonLeadMailer {

    private final LeadSmtpSender smtp;
    private final MessageSource messages;

    @Value("${booqi.leads.notify-to:}")
    private String notifyTo;
    @Value("${booqi.leads.reply-to:}")
    private String replyTo;
    @Value("${booqi.leads.admin-base-url:https://admin.getbooqi.tech/super-cloundo}")
    private String adminBase;

    @Async
    public void notifyTeam(SalonLead l) {
        try {
            Locale en = Locale.ENGLISH;
            String link = adminBase.replaceAll("/+$", "") + "/salon-leads?lead=" + l.publicId();
            String subject = messages.getMessage("lead.team.subject", new Object[] {l.salonName(), l.address()}, en);
            String body = messages.getMessage("lead.team.body", new Object[] {l.salonName(), l.contactName(), l.phone(),
                    l.email(), l.address(), nz(l.instagram()), nz(l.preferredTime()), nz(l.source()), nz(l.message()),
                    l.locale(), link}, en);
            if (notifyTo == null || notifyTo.isBlank()) {
                log.info("Salon lead {} received (booqi.leads.notify-to is empty, team email not sent)", l.publicId());
                return;
            }
            if (!smtp.ready()) {
                log.warn("Salon lead {} stored; leads SMTP is disabled or has no credentials, team email skipped", l.publicId());
                return;
            }
            smtp.send(notifyTo.trim(), subject, body, null);
        } catch (Exception e) {
            log.warn("Lead team email failed: {}", e.toString());
        }
    }

    @Async
    public void autoReply(SalonLead l) {
        try {
            Locale loc = Locale.forLanguageTag(l.locale());
            String subject = messages.getMessage("lead.reply.subject", null, loc);
            String body = messages.getMessage("lead.reply.body", new Object[] {l.contactName(), contact(loc)}, loc).strip();
            if (!smtp.ready()) {
                log.warn("Salon lead {} stored; leads SMTP is disabled or has no credentials, auto-reply skipped", l.publicId());
                return;
            }
            smtp.send(l.email(), subject, body, replyTo);
        } catch (Exception e) {
            log.warn("Lead auto-reply failed: {}", e.toString());
        }
    }

    @Async
    public void followUp(SalonLead l, String subject, String body) {
        try {
            if (!smtp.ready()) {
                log.warn("Salon lead {} follow-up skipped: leads SMTP is disabled or has no credentials", l.publicId());
                return;
            }
            smtp.send(l.email(), subject, body, replyTo);
        } catch (Exception e) {
            log.warn("Lead follow-up failed: {}", e.toString());
        }
    }

    /** Admin test: sends a short mail to notify-to, synchronously so the admin sees the outcome. */
    public String sendTest() {
        if (notifyTo == null || notifyTo.isBlank()) return "NO_NOTIFY_TO";
        if (!smtp.ready()) return "SMTP_NOT_READY";
        try {
            smtp.send(notifyTo.trim(), "booqi test email", "This is a test email from the booqi salon-requests inbox.", null);
            return "SENT";
        } catch (Exception e) {
            log.warn("Lead test email failed: {}", e.toString());
            return "FAILED";
        }
    }

    private String contact(Locale loc) {
        if (replyTo == null || replyTo.isBlank()) return "";
        return messages.getMessage("lead.reply.contact", new Object[] {replyTo.trim()}, loc);
    }

    private static String nz(String s) {
        return s == null || s.isBlank() ? "-" : s;
    }
}
