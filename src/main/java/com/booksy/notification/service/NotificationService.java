package com.booksy.notification.service;

import com.booksy.notification.dto.BookingNotificationEvent;
import com.booksy.notification.dto.NotificationResult;
import com.booksy.notification.model.NotificationLog;
import com.booksy.notification.repository.NotificationLogRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
@Slf4j
public class NotificationService {

    /** #202: purge notification_log PII on a schedule. */
    @org.springframework.scheduling.annotation.Scheduled(cron = "${notification.log-purge-cron:0 30 3 * * *}")
    public void purgeOldLogs() {
        int deleted = logRepository.deleteOlderThan(java.time.LocalDateTime.now().minusDays(logRetentionDays));
        if (deleted > 0) log.info("Purged {} notification_log rows older than {} days", deleted, logRetentionDays);
    }

    private final JavaMailSender mailSender;
    private final EmailTemplateService templateService;
    private final NotificationLogRepository logRepository;

    @Value("${notification.email.from:noreply@booksy.com}")
    private String fromEmail;

    @Value("${notification.email.enabled:false}")  // #124: match application.yml
    private boolean emailEnabled;

    @Value("${notification.dedup-window-minutes:10}")
    private long dedupWindowMinutes;

    @Value("${notification.log-retention-days:90}")
    private int logRetentionDays;

    public NotificationResult sendBookingNotification(BookingNotificationEvent event) {
        if (event.clientEmail() == null || event.clientEmail().isBlank()) {
            log.warn("No client email for booking {}, skipping notification", event.bookingId());
            return new NotificationResult(false, "No recipient email");
        }
        // #211: don't send the same booking event twice within the dedup window
        // (Stripe/webhook retries, double submits).
        if (event.bookingId() != null && dedupWindowMinutes > 0
                && logRepository.countRecentSent(event.bookingId(), event.eventType(),
                        java.time.LocalDateTime.now().minusMinutes(dedupWindowMinutes)) > 0) {
            log.info("Duplicate {} notification for booking {} within {}m — skipping",
                    event.eventType(), event.bookingId(), dedupWindowMinutes);
            return new NotificationResult(true, "Duplicate suppressed");
        }

        String subject;
        String body;
        switch (event.eventType() == null ? "" : event.eventType()) {
            case "BOOKING_CANCELLED" -> {
                subject = templateService.bookingCancelledSubject(event);
                body = templateService.bookingCancelledBody(event);
            }
            case "BOOKING_UPDATED" -> {
                subject = templateService.bookingUpdatedSubject(event);
                body = templateService.bookingUpdatedBody(event);
            }
            case "BOOKING_CONFIRMED" -> {
                subject = templateService.bookingConfirmedSubject(event);
                body = templateService.bookingConfirmedBody(event);
            }
            default -> {
                // An unknown event type must not masquerade as a fresh confirmation (#57).
                log.warn("Unknown booking notification event type '{}' for booking {} — sending update template",
                        event.eventType(), event.bookingId());
                subject = templateService.bookingUpdatedSubject(event);
                body = templateService.bookingUpdatedBody(event);
            }
        }

        NotificationLog logEntry = new NotificationLog();
        logEntry.setBookingId(event.bookingId());
        logEntry.setRecipientEmail(event.clientEmail());
        logEntry.setRecipientPhone(event.clientPhone());
        logEntry.setType(event.eventType());
        logEntry.setSubject(subject);
        logEntry.setBody(body);

        if (!emailEnabled) {
            log.info("Email disabled. Would send '{}' to {}", subject, event.clientEmail());
            logEntry.setStatus("SKIPPED");
            logRepository.save(logEntry);
            return new NotificationResult(true, "Email disabled, logged only");
        }

        try {
            SimpleMailMessage message = new SimpleMailMessage();
            message.setFrom(fromEmail);
            message.setTo(event.clientEmail());
            message.setSubject(subject);
            message.setText(body);
            mailSender.send(message);
            logEntry.setStatus("SENT");
            logRepository.save(logEntry);
            log.info("Sent {} notification to {} for booking {}", event.eventType(), event.clientEmail(), event.bookingId());
            return new NotificationResult(true, "Email sent");
        } catch (Exception ex) {
            log.error("Failed to send notification for booking {}: {}", event.bookingId(), ex.getMessage());
            logEntry.setStatus("FAILED");
            logEntry.setErrorMessage(ex.getMessage());
            logRepository.save(logEntry);
            return new NotificationResult(false, ex.getMessage());
        }
    }
}
