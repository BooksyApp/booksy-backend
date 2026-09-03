package com.booksy.notification.service;

import com.booksy.notification.model.NotificationLog;
import com.booksy.notification.repository.NotificationLogRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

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

    @Value("${notification.email.from:noreply@booksy.com}")
    private String fromEmail;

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
