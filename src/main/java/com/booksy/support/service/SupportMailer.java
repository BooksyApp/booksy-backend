package com.booksy.support.service;

import java.util.List;
import java.util.Locale;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.MessageSource;
import org.springframework.stereotype.Component;

import com.booksy.notification.api.PlatformMessageApi;
import com.booksy.support.model.RequesterType;
import com.booksy.support.model.SupportTicket;

/**
 * The few emails a ticket sends. Text comes from messages_*.properties (support.*) and goes out
 * through the notification module's platform-message contract, so it shares the log and the
 * template with every other platform email. A mail failure is logged, never thrown: a ticket
 * that was saved must not look failed because the mail server was slow.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class SupportMailer {

    private final PlatformMessageApi mail;
    private final MessageSource messages;
    private final GuestLinks guestLinks;

    @Value("${support.ops-email:}")
    private String opsEmail;

    public void created(SupportTicket t, String firstMessage) {
        send(t, "support.created", t.ref(), t.subject(), excerpt(firstMessage), linkLine(t));
        if (opsEmail != null && !opsEmail.isBlank()) {
            // Ops read English whatever language the requester wrote in.
            Locale en = Locale.ENGLISH;
            String subject = messages.getMessage("support.ops.subject",
                    new Object[] {t.ref(), t.category().name(), t.subject()}, en);
            String body = messages.getMessage("support.ops.body",
                    new Object[] {t.ref(), t.requesterType().name(), t.name() == null ? "-" : t.name(), t.email(),
                            t.category().name(), t.subject(), excerpt(firstMessage)}, en);
            deliver(opsEmail, subject, body);
        }
    }

    public void adminReplied(SupportTicket t, String body) {
        send(t, "support.reply", t.ref(), t.subject(), excerpt(body), linkLine(t));
    }

    public void resolved(SupportTicket t) {
        send(t, "support.resolved", t.ref(), t.subject(), linkLine(t));
    }

    private String linkLine(SupportTicket t) {
        // A signed-in person reads the thread in the app; a guest has nothing but this link.
        return t.userId() == null ? guestLinks.url(t) : "";
    }

    private void send(SupportTicket t, String key, Object... args) {
        Locale locale = Locale.forLanguageTag(t.locale() == null ? "en" : t.locale());
        // Azerbaijani writes to salon people with "siz" (a ".formal" variant of the key) and to customers with "sən".
        boolean formal = t.requesterType() == RequesterType.BUSINESS_OWNER || t.requesterType() == RequesterType.STAFF;
        String subject = text(key + ".subject", args, locale, formal);
        String body = text(key + ".body", args, locale, formal).strip();
        deliver(t.email(), subject, body);
    }

    private String text(String code, Object[] args, Locale locale, boolean formal) {
        if (formal) {
            String v = messages.getMessage(code + ".formal", args, null, locale);
            if (v != null) return v;
        }
        return messages.getMessage(code, args, locale);
    }

    private void deliver(String to, String subject, String body) {
        try {
            mail.broadcastEmail(List.of(to), subject, body);
        } catch (Exception e) {
            log.warn("Support email to {} failed: {}", com.booksy.platform.LogMask.email(to), e.toString());
        }
    }

    private static String excerpt(String s) {
        if (s == null) return "";
        String t = s.strip();
        return t.length() > 600 ? t.substring(0, 600) + "..." : t;
    }
}
