package com.booksy.notification.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import com.booksy.notification.dto.BookingNotificationEvent;
import com.booksy.notification.dto.NotificationResult;
import com.booksy.notification.model.NotificationLog;
import com.booksy.notification.repository.NotificationLogRepository;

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

    private final EmailTemplateService templateService;
    private final NotificationLogRepository logRepository;
    private final NotificationSender sender;   // #210: does the blocking SMTP send, @Async
    private final com.booksy.notification.repository.DeviceTokenRepository deviceTokenRepository;
    private final PushNotificationSender pushSender;   // #305: the push channel, @Async
    private final org.springframework.context.MessageSource messageSource;   // #306
    private final SmsNotificationSender smsSender;   // #287: the SMS channel, @Async
    private final org.springframework.jdbc.core.JdbcTemplate jdbc;   // #287: allow_sms_notifications lookup
    private final NotificationSettingsService notificationSettings;   // salon-hub Setup > Notifications

    @Value("${notification.email.enabled:false}")  // #124: match application.yml
    private boolean emailEnabled;

    @Value("${notification.dedup-window-minutes:10}")
    private long dedupWindowMinutes;

    @Value("${notification.log-retention-days:90}")
    private int logRetentionDays;

    @Value("${notification.retry-max-attempts:5}")
    private int retryMaxAttempts;

    @Value("${notification.retry-max-age-hours:24}")
    private int retryMaxAgeHours;

    /** The event carries no businessId, so it is resolved from the booking it belongs to. */
    private Long businessIdForBooking(Long bookingId) {
        if (bookingId == null) return null;
        try {
            java.util.List<Long> ids = jdbc.queryForList(
                    "SELECT business_id FROM appointments WHERE id = ?", Long.class, bookingId);
            return ids.isEmpty() ? null : ids.get(0);
        } catch (Exception e) {
            return null;   // unknown business — fall through and send, as before
        }
    }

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

        // The salon's own choice about this kind of message. Until Setup > Notifications
        // existed there was no way to make one, so every business got every email.
        Long settingsBusinessId = businessIdForBooking(event.bookingId());
        if (settingsBusinessId != null
                && !notificationSettings.isEnabled(settingsBusinessId, event.eventType())) {
            log.info("{} notification for booking {} suppressed by business {} settings",
                    event.eventType(), event.bookingId(), settingsBusinessId);
            return new NotificationResult(true, "Disabled by business settings");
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
            case "BOOKING_RESCHEDULED" -> {
                subject = templateService.bookingRescheduledSubject(event);
                body = templateService.bookingRescheduledBody(event);
            }
            case "BOOKING_CONFIRMED" -> {
                subject = templateService.bookingConfirmedSubject(event);
                body = templateService.bookingConfirmedBody(event);
            }
            case "BOOKING_REMINDER" -> {   // #241
                subject = templateService.bookingReminderSubject(event);
                body = templateService.bookingReminderBody(event);
            }
            case "REVIEW_REQUEST" -> {
                subject = templateService.reviewRequestSubject(event);
                body = templateService.reviewRequestBody(event);
            }
            case "PAYMENT_FAILED" -> {
                subject = templateService.paymentFailedSubject(event);
                body = templateService.paymentFailedBody(event);
            }
            default -> {
                // An unknown event type must not masquerade as a fresh confirmation (#57).
                log.warn("Unknown booking notification event type '{}' for booking {} — sending update template",
                        event.eventType(), event.bookingId());
                subject = templateService.bookingUpdatedSubject(event);
                body = templateService.bookingUpdatedBody(event);
            }
        }

        // #305/#287: push and SMS are separate channels from email — fire them
        // regardless of whether email is enabled/skipped.
        pushToDevices(event.clientEmail(), subject, body);
        sendSmsIfAllowed(event.clientEmail(), event.clientPhone(), body);

        NotificationLog logEntry = new NotificationLog();
        logEntry.setBookingId(event.bookingId());
        logEntry.setRecipientEmail(event.clientEmail());
        // #214/#287: the DB row still doesn't persist the phone (the #202 purge exists
        // to minimise stored PII) — the SMS send above uses event.clientPhone()
        // directly, never anything read back out of notification_log.
        logEntry.setType(event.eventType());
        logEntry.setSubject(subject);
        logEntry.setBody(body);

        if (!emailEnabled) {
            log.info("Email disabled. Would send '{}' to {}", subject, event.clientEmail());
            logEntry.setStatus("SKIPPED");
            logRepository.save(logEntry);
            return new NotificationResult(true, "Email disabled, logged only");
        }

        // #210: persist as PENDING and hand the blocking SMTP send to the async sender —
        // the caller's thread (a servlet thread for POST /api/notifications/booking-event)
        // returns immediately. #212: a FAILED row is retried by retryFailedDeliveries().
        logEntry.setStatus("PENDING");
        logRepository.save(logEntry);
        sender.deliver(logEntry.getId());
        return new NotificationResult(true, "Notification queued");
    }

    /** #279: a distinct, appointment-less notification — the waitlisted client has no booking yet. */
    public NotificationResult sendWaitlistNotification(com.booksy.notification.api.WaitlistNotification n) {
        if (n.clientEmail() == null || n.clientEmail().isBlank()) {
            return new NotificationResult(false, "No recipient email");
        }
        java.util.Locale locale = java.util.Locale.forLanguageTag(
                com.booksy.util.LocaleSupport.normalize(n.locale()));
        String subject = messageSource.getMessage("waitlist.available.subject",
                new Object[] {n.serviceName()}, locale);
        String body = messageSource.getMessage("waitlist.available.body",
                new Object[] {n.clientName(), n.serviceName(), n.preferredDate(),
                        n.businessName() != null ? n.businessName()
                                : messageSource.getMessage("common.us", null, locale)},
                locale);

        pushToDevices(n.clientEmail(), subject, body);
        // #287: this path sent email and push but not SMS, unlike sendBookingNotification.
        // A freed slot goes to whoever books it first, so the one message that most needs
        // to arrive immediately was the one missing its fastest channel.
        sendSmsIfAllowed(n.clientEmail(), n.clientPhone(), body);

        NotificationLog logEntry = new NotificationLog();
        logEntry.setRecipientEmail(n.clientEmail());
        logEntry.setType("WAITLIST_AVAILABLE");
        logEntry.setSubject(subject);
        logEntry.setBody(body);

        if (!emailEnabled) {
            log.info("Email disabled. Would send '{}' to {}", subject, n.clientEmail());
            logEntry.setStatus("SKIPPED");
            logRepository.save(logEntry);
            return new NotificationResult(true, "Email disabled, logged only");
        }

        logEntry.setStatus("PENDING");
        logRepository.save(logEntry);
        sender.deliver(logEntry.getId());
        return new NotificationResult(true, "Notification queued");
    }

    /** #305: fan out to every active device the recipient has registered. Never throws —
     * a missing/absent registration (the common case today) is simply a no-op. */
    private void pushToDevices(String recipientEmail, String title, String body) {
        if (recipientEmail == null || recipientEmail.isBlank()) return;
        for (var device : deviceTokenRepository.findByOwnerEmailAndActiveTrue(recipientEmail)) {
            pushSender.send(device.getToken(), title, body);
        }
    }

    /**
     * #287: SMS respects the client's {@code allow_sms_notifications} preference —
     * the one channel with a real per-message cost and a real opt-out expectation
     * (unlike email/push, which have no such toggle today). Looked up by email across
     * all businesses (a client's SMS preference is personal, not business-specific);
     * defaults to allowed when the client has no stored preference or no client
     * record exists at all (e.g. a first-time customer-app booking).
     */
    private void sendSmsIfAllowed(String recipientEmail, String phone, String body) {
        if (phone == null || phone.isBlank()) return;
        Boolean allowed;
        try {
            allowed = jdbc.queryForObject(
                    "SELECT allow_sms_notifications FROM clients WHERE email = ? "
                            + "ORDER BY updated_at DESC LIMIT 1",
                    Boolean.class, recipientEmail);
        } catch (Exception ex) {
            allowed = null; // no client record — default to allowed
        }
        if (Boolean.FALSE.equals(allowed)) {
            log.info("SMS suppressed for {}: opted out via allow_sms_notifications", recipientEmail);
            return;
        }
        smsSender.send(phone, body);
    }

    /** #212: re-send notifications that failed transiently, up to a per-row attempt cap. */
    @org.springframework.scheduling.annotation.Scheduled(cron = "${notification.retry-cron:0 */5 * * * *}")
    public void retryFailedDeliveries() {
        if (!emailEnabled) return;
        java.time.LocalDateTime notBefore = java.time.LocalDateTime.now().minusHours(retryMaxAgeHours);
        var pending = new java.util.ArrayList<>(logRepository.findByStatusAndAttemptsLessThanAndCreatedAtAfter(
                "FAILED", retryMaxAttempts, notBefore));
        // Also PENDING rows left for more than two minutes: their send never ran (the async
        // task failed before it started), and nothing else would ever pick them up.
        pending.addAll(logRepository.findByStatusAndCreatedAtBetween(
                "PENDING", notBefore, java.time.LocalDateTime.now().minusMinutes(2)));
        if (pending.isEmpty()) return;
        log.info("Retrying {} failed notification(s)", pending.size());
        for (NotificationLog entry : pending) {
            sender.deliver(entry.getId());
        }
    }
}
