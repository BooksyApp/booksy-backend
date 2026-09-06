package com.booksy.notification.service;

import jakarta.annotation.PostConstruct;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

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

    // #496: no default. The previous one was noreply@booksy.com — a domain we do not
    // own, so every message it sent was guaranteed to fail SPF and was impersonating
    // another company. application.yml supplies a harmless localhost value for dev and
    // the prod profile requires NOTIFICATION_FROM_EMAIL outright.
    @Value("${notification.email.from:}")
    private String fromEmail;

    @Value("${notification.email.enabled:false}")
    private boolean emailEnabled;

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
     */
    @Async
    @Transactional
    public void deliver(Long logId) {
        NotificationLog entry = logRepository.findById(logId).orElse(null);
        if (entry == null) {
            return;
        }
        entry.setAttempts(entry.getAttempts() + 1);
        try {
            SimpleMailMessage message = new SimpleMailMessage();
            message.setFrom(fromEmail);
            message.setTo(entry.getRecipientEmail());
            message.setSubject(entry.getSubject());
            message.setText(entry.getBody());
            mailSender.send(message);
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
