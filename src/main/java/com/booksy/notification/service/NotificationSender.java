package com.booksy.notification.service;

import jakarta.annotation.PostConstruct;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import com.booksy.notification.model.NotificationLog;
import com.booksy.notification.repository.NotificationLogRepository;

/**
 * #210: the blocking SMTP {@code send()} runs here, off the request thread, so a slow
 * mail server never stalls booking creation or a notification API call.
 *
 * A separate bean from {@link NotificationService} so Spring's {@code @Async} proxy
 * actually applies when the service (or the retry scheduler) invokes it.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class NotificationSender {

    private final JavaMailSender mailSender;
    private final NotificationLogRepository logRepository;
    private final NotificationSettingsService notificationSettings;
    private final com.booksy.platform.mail.TestRecipientRouter testRouter;

    // #496: no default. The previous one was noreply@booksy.com — a domain we do not
    // own, so every message it sent was guaranteed to fail SPF and was impersonating
    // another company. application.yml supplies a harmless localhost value for dev and
    // the prod profile requires NOTIFICATION_FROM_EMAIL outright.
    @Value("${notification.email.from:}")
    private String fromEmail;

    @Value("${notification.email.enabled:false}")
    private boolean emailEnabled;

    @Value("${app.site-url:https://srv1946733.hstgr.cloud}")
    private String siteUrl;

    @Value("${spring.mail.username:}")
    private String smtpUsername;

    @Value("${spring.mail.password:}")
    private String smtpPassword;

    /**
     * #496: notifications configured on with no SMTP credentials used to fail silently,
     * once per message, deep in an @Async thread — invitations simply never arrived and
     * nothing said why. Say it once, loudly, at startup.
     */
    @PostConstruct
    void warnIfMisconfigured() {
        if (!emailEnabled) {
            log.warn("Email notifications are DISABLED (notification.email.enabled=false). "
                    + "Invitations and reminders will be recorded but never sent.");
            return;
        }
        if (smtpUsername.isBlank() || smtpPassword.isBlank()) {
            log.error("Email notifications are ENABLED but SMTP credentials are missing "
                    + "(spring.mail.username / spring.mail.password). Every send will fail.");
        }
        if (fromEmail == null || fromEmail.isBlank() || fromEmail.endsWith("@localhost")) {
            log.error("Email notifications are ENABLED but the sender address is '{}'. "
                    + "Set NOTIFICATION_FROM_EMAIL to an address on a domain you control, "
                    + "with SPF/DKIM/DMARC published, or nothing will be delivered.", fromEmail);
        }
    }

    /**
     * Send the email for one {@link NotificationLog} row and record the outcome
     * (SENT / FAILED) plus an incremented attempt count.
     *
     * Not @Transactional: that held a database connection for the whole SMTP exchange (a
     * second or two with Gmail), so a burst of bookings drained the pool and new bookings
     * then failed to get a connection — and their own confirmation emails were lost. The
     * read and the save are each their own short transaction.
     */
    @Async
    public void deliver(Long logId) {
        NotificationLog entry = logRepository.findById(logId).orElse(null);
        if (entry == null) {
            return;
        }
        entry.setAttempts(entry.getAttempts() + 1);
        // Test accounts never reach the real SMTP provider: Mailpit sink, or not sent at all.
        JavaMailSender target = mailSender;
        boolean test = testRouter.isTest(entry.getRecipientEmail());
        if (test) {
            target = testRouter.sink();
            if (target == null) {
                entry.setStatus("SUPPRESSED");
                entry.setRoutedTo("test_suppressed");
                entry.setErrorMessage("test account and no MAIL_TEST_SINK_HOST: not sent");
                log.info("Test-account email {} to {} not sent: no test sink configured",
                        entry.getType(), com.booksy.platform.LogMask.email(entry.getRecipientEmail()));
                logRepository.save(entry);
                return;
            }
            entry.setRoutedTo("test_sink");
        }
        try {
            // HTML with the plain text as the alternative part: it used to be bare text with
            // long raw links. Sender shown as "booqi" rather than a bare address.
            jakarta.mail.internet.MimeMessage message = target.createMimeMessage();
            org.springframework.mail.javamail.MimeMessageHelper helper =
                    new org.springframework.mail.javamail.MimeMessageHelper(message, true, "UTF-8");
            // The platform's verified address stays; the salon chooses the name and where replies go.
            var identity = entry.getType() != null && entry.getType().startsWith("SALON_")
                    ? notificationSettings.salonAlertIdentity(entry.getBookingId())
                    : notificationSettings.emailIdentityForBooking(entry.getBookingId());
            helper.setFrom(fromEmail, identity.map(NotificationSettingsService.EmailIdentity::displayName).orElse("booqi"));
            identity.map(NotificationSettingsService.EmailIdentity::replyTo).ifPresent(r -> {
                try { helper.setReplyTo(r); } catch (Exception ignored) { /* a bad reply-to must not stop the mail */ }
            });
            helper.setTo(entry.getRecipientEmail());
            helper.setSubject(entry.getSubject());
            // The body carries the text and the HTML rendered with the notification (EmailEnvelope);
            // an older row or a plain broadcast has only text, which is laid out in the same design.
            var envelope = com.booksy.notification.email.EmailEnvelope.unpack(entry.getBody());
            String html = envelope.html() != null ? envelope.html()
                    : EmailTemplate.html(entry.getSubject(), envelope.text(), siteUrl);
            helper.setText(envelope.text(), html);
            if (envelope.ics() != null) {
                // Apple Mail, Outlook and phones offer "add to calendar" straight from the attachment.
                helper.addAttachment("booqi.ics", new org.springframework.core.io.ByteArrayResource(
                        envelope.ics().getBytes(java.nio.charset.StandardCharsets.UTF_8)), "text/calendar; charset=UTF-8");
            }
            target.send(message);
            entry.setStatus("SENT");
            entry.setErrorMessage(null);
            log.info("Sent {} notification to {} for booking {} (attempt {})",
                    entry.getType(), entry.getRecipientEmail(), entry.getBookingId(), entry.getAttempts());
        } catch (Exception ex) {
            entry.setStatus("FAILED");
            entry.setErrorMessage(ex.getMessage());
            log.error("Failed to send notification {} for booking {} (attempt {}): {}",
                    entry.getId(), entry.getBookingId(), entry.getAttempts(), ex.getMessage());
        }
        logRepository.save(entry);
    }
}
