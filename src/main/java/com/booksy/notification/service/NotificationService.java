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
    @net.javacrumbs.shedlock.spring.annotation.SchedulerLock(name = "notificationLogPurge", lockAtMostFor = "PT30M", lockAtLeastFor = "PT5M")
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
    private final NotificationSettingsService notificationSettings;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private SalonPushService salonPrefs;   // per-person e-mail switches; null in unit tests   // salon-hub Setup > Notifications
    // Reminders choose one channel in the salon's order; SMS goes through the gateway (balance, STOP, outbox).
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.booksy.notification.channel.ReminderRouter reminderRouter;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.booksy.notification.channel.SmsGateway smsGateway;
    // The customer's own per-type, per-channel choices (/me/settings).
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private CustomerNotificationPrefs customerPrefs;
    // Native push to the customer app (short AZ text + route data); null in unit tests, which keep the plain path.
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private CustomerPush customerPush;
    // The single channel decision (email by default, push when the person has the app; SMS/WhatsApp off).
    // Null only in unit tests, which keep the plain path.
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private NotificationChannelPolicy policy;

    /** Reminder and change messages are the customer's to switch off; confirmation and cancellation are not. */
    private static String prefType(String eventType) {
        if (eventType == null) return null;
        return switch (eventType) {
            case "BOOKING_REMINDER" -> "BOOKING_REMINDER";
            case "BOOKING_UPDATED", "BOOKING_RESCHEDULED", "BOOKING_VISIT_CHANGED" -> "BOOKING_CHANGE";
            default -> null;
        };
    }

    private boolean customerAllows(String email, String type, String channel) {
        return type == null || customerPrefs == null || customerPrefs.allows(email, type, channel);
    }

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

    /** Kinds of email that go once per visit, not once per service in it. */
    private static final java.util.Set<String> PER_VISIT =
            java.util.Set.of("BOOKING_CONFIRMED", "BOOKING_REMINDER", "BOOKING_CANCELLED", "BOOKING_PENDING", "BOOKING_DECLINED");

    private final java.util.concurrent.ConcurrentHashMap<String, Object> visitLocks =
            new java.util.concurrent.ConcurrentHashMap<>();

    /** How long the first email of a new multi-service visit waits for the visit's other services to be saved. */
    @Value("${notification.visit-settle-ms:2000}")
    private long visitSettleMs = 2000;

    private record VisitRow(String service, java.time.LocalTime start, java.time.LocalTime end,
                            java.math.BigDecimal price, String status) {}

    private String visitIdOf(Long bookingId) {
        if (bookingId == null) return null;
        try {
            java.util.List<String> ids = jdbc.queryForList(
                    "SELECT visit_id::text FROM appointments WHERE id = ? AND visit_id IS NOT NULL", String.class, bookingId);
            return ids == null || ids.isEmpty() ? null : ids.get(0);
        } catch (Exception e) {
            return null;
        }
    }

    private java.util.List<VisitRow> visitRows(String visitId) {
        java.util.List<VisitRow> out = new java.util.ArrayList<>();
        try {
            for (var r : jdbc.queryForList("SELECT service_name, start_time, end_time, price, status FROM appointments "
                    + "WHERE visit_id = ?::uuid ORDER BY start_time, id", visitId)) {
                out.add(new VisitRow(String.valueOf(r.get("service_name")),
                        r.get("start_time") instanceof java.sql.Time t ? t.toLocalTime() : null,
                        r.get("end_time") instanceof java.sql.Time t ? t.toLocalTime() : null,
                        r.get("price") instanceof java.math.BigDecimal b ? b : null,
                        String.valueOf(r.get("status"))));
            }
        } catch (Exception e) {
            return null; // unknown: fall back to the single service
        }
        return out;
    }

    /** Has this visit already had this kind of email (sent, queued or logged) within the dedup window? */
    private boolean visitAlreadyNotified(String visitId, String type) {
        try {
            Long n = jdbc.queryForObject("SELECT COUNT(*) FROM notification_log n JOIN appointments a ON a.id = n.booking_id "
                    + "WHERE a.visit_id = ?::uuid AND n.type = ? AND n.status <> 'FAILED' AND n.created_at > ?",
                    Long.class, visitId, type,
                    java.time.LocalDateTime.now().minusMinutes(Math.max(dedupWindowMinutes, 10)));
            return n != null && n > 0;
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * A multi-service visit gets ONE confirmation, reminder and cancellation, whichever of its
     * services triggered it and however many triggers fire: the first one (per visit, under a
     * lock) waits briefly for the rest of the visit to be saved, sends one email listing every
     * service, and later triggers for the same visit find it in the log and stop. A cancellation
     * of only some services of a visit stays per service.
     */
    public NotificationResult sendBookingNotification(BookingNotificationEvent event) {
        String type = event.eventType() == null ? "" : event.eventType();
        String visitId = PER_VISIT.contains(type) ? visitIdOf(event.bookingId()) : null;
        if (visitId == null) return sendOne(event);
        if (visitLocks.size() > 1000) visitLocks.clear();
        synchronized (visitLocks.computeIfAbsent(visitId, k -> new Object())) {
            if (visitAlreadyNotified(visitId, type)) {
                log.info("{} for visit {} already sent — skipping booking {}", type, visitId, event.bookingId());
                return new NotificationResult(true, "Duplicate visit notification suppressed");
            }
            if (!"BOOKING_REMINDER".equals(type) && visitSettleMs > 0) {
                try {
                    Thread.sleep(visitSettleMs);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                }
            }
            java.util.List<VisitRow> rows = visitRows(visitId);
            // H-01: the visit was rolled back while this email waited (a service of it could not
            // be booked, so the rest were removed): there is nothing to confirm any more.
            if ("BOOKING_CONFIRMED".equals(type) && rows != null
                    && rows.stream().allMatch(r -> "CANCELLED".equalsIgnoreCase(r.status()))) {
                log.info("Visit {} was rolled back before its confirmation — not sending", visitId);
                return new NotificationResult(true, "Visit rolled back");
            }
            if (rows == null || rows.size() < 2) return sendOne(event);
            boolean cancel = "BOOKING_CANCELLED".equals(type);
            boolean allCancelled = rows.stream().allMatch(r -> "CANCELLED".equalsIgnoreCase(r.status()));
            if (cancel && !allCancelled) return sendOne(event);   // part of the visit: its own email
            java.util.List<VisitRow> counted = rows.stream()
                    .filter(r -> cancel || !"CANCELLED".equalsIgnoreCase(r.status())).toList();
            if (counted.isEmpty()) return sendOne(event);
            java.time.LocalTime start = counted.stream().map(VisitRow::start).filter(java.util.Objects::nonNull)
                    .min(java.util.Comparator.naturalOrder()).orElse(null);
            java.time.LocalTime end = counted.stream().map(VisitRow::end).filter(java.util.Objects::nonNull)
                    .max(java.util.Comparator.naturalOrder()).orElse(null);
            java.math.BigDecimal total = counted.stream().allMatch(r -> r.price() != null)
                    ? counted.stream().map(VisitRow::price).reduce(java.math.BigDecimal.ZERO, java.math.BigDecimal::add)
                    : event.price();
            BookingNotificationEvent visit = new BookingNotificationEvent(event.bookingId(), event.eventType(),
                    event.clientEmail(), event.clientName(), event.clientPhone(),
                    String.join(" + ", counted.stream().map(VisitRow::service).toList()), event.staffName(),
                    event.businessName(), event.appointmentDate(),
                    start != null ? start.toString() : event.startTime(), end != null ? end.toString() : event.endTime(),
                    total, event.locale(), event.serviceMessage(), event.cancelledService(), event.remainingServices(),
                    event.remainingStart(), event.remainingEnd(), event.remainingTotal(), event.consentFormUrl(),
                    event.selfService());
            return sendOne(visit);
        }
    }

    private NotificationResult sendOne(BookingNotificationEvent event) {
        boolean reminderEvent = "BOOKING_REMINDER".equals(event.eventType());
        if ((event.clientEmail() == null || event.clientEmail().isBlank())
                && !(reminderEvent && event.clientPhone() != null && !event.clientPhone().isBlank())) {
            log.warn("No client email for booking {}, skipping notification", event.bookingId());
            return new NotificationResult(false, "No recipient email");
        }
        // #211: don't send the same booking event twice within the dedup window
        // (Stripe/webhook retries, double submits).
        // A time change is a new fact each time: a second change minutes after the first (customer moved it,
        // then the salon moved it again) must still reach the customer. Only a double submit, within a minute, is a duplicate.
        boolean timeChange = event.eventType() != null && (event.eventType().startsWith("BOOKING_RESCHEDULED")
                || event.eventType().startsWith("BOOKING_UPDATED") || event.eventType().startsWith("BOOKING_VISIT_CHANGED"));
        long dedupMinutes = timeChange ? Math.min(dedupWindowMinutes, 1) : dedupWindowMinutes;
        if (event.bookingId() != null && dedupMinutes > 0
                && logRepository.countRecentSent(event.bookingId(), event.eventType(),
                        java.time.LocalDateTime.now().minusMinutes(dedupMinutes)) > 0) {
            log.info("Duplicate {} notification for booking {} within {}m — skipping",
                    event.eventType(), event.bookingId(), dedupMinutes);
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

        String prefType = prefType(event.eventType());
        boolean prefEmail = customerAllows(event.clientEmail(), prefType, "email");
        boolean prefPush = customerAllows(event.clientEmail(), prefType, "push");
        boolean prefSms = customerAllows(event.clientEmail(), prefType, "sms");

        String subject;
        String body;
        switch (event.eventType() == null ? "" : event.eventType()) {
            case "BOOKING_CANCELLED" -> {
                subject = templateService.bookingCancelledSubject(event);
                body = templateService.bookingCancelledBody(event);
            }
            case "BOOKING_PENDING" -> {
                subject = templateService.bookingPendingSubject(event);
                body = templateService.bookingPendingBody(event);
            }
            case "BOOKING_DECLINED" -> {
                subject = templateService.bookingDeclinedSubject(event);
                body = templateService.bookingDeclinedBody(event);
            }
            case "BOOKING_UPDATED" -> {
                subject = templateService.bookingUpdatedSubject(event);
                body = templateService.bookingUpdatedBody(event);
            }
            case "BOOKING_VISIT_CHANGED" -> {
                subject = templateService.visitChangedSubject(event);
                body = templateService.visitChangedBody(event);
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
        // Each channel also has the salon's own switch (Setup > Notifications).
        if (!prefEmail && !prefPush && !prefSms) {
            return new NotificationResult(true, "Switched off by the customer");
        }
        if (reminderEvent && reminderRouter != null && settingsBusinessId != null) {
            // One reminder, on the first allowed channel that works (push, then email; SMS/WhatsApp only if the platform enables them).
            var routed = reminderRouter.route(event, settingsBusinessId, subject, body, prefEmail, prefPush, prefSms);
            if (routed.duplicate()) return new NotificationResult(true, "Duplicate suppressed");
            if (routed.chosen() == null) return new NotificationResult(false, "No reminder channel available");
            if (!"email".equals(routed.chosen())) {
                logNonEmail(event.bookingId(), event.clientEmail(), event.eventType(), subject, routed.chosen());
                return new NotificationResult(true, "Reminder sent via " + routed.chosen());
            }
            // email chosen: falls through to the usual queued email below
        } else if (policy != null) {
            // The channel policy: PUSH when the person has the app and push is allowed, else EMAIL; never SMS/WhatsApp.
            var channel = policy.resolve(settingsBusinessId, event.clientEmail(),
                    NotificationChannelPolicy.Audience.CUSTOMER, event.eventType());
            if (channel == NotificationChannelPolicy.Channel.PUSH && prefPush && customerPush != null) {
                if (customerPush.booking(event, settingsBusinessId, subject, body)) {
                    logNonEmail(event.bookingId(), event.clientEmail(), event.eventType(), subject, "PUSH");
                    return new NotificationResult(true, "Sent via push");
                }
                log.info("Push for booking {} was not delivered — falling back to email", event.bookingId());
            }
            if (channel == null || !policy.emailAllowed(settingsBusinessId)) {
                return new NotificationResult(true, "No channel allowed for this salon");
            }
            if (prefSms && policy.smsAllowed(settingsBusinessId)) {
                sendSmsIfAllowed(event.clientEmail(), event.clientPhone(), body, settingsBusinessId, event.bookingId());
            }
        } else {
            // App push is free and the customer has their own switch for it, so the salon's "push"
            // channel switch (business_notification_settings.push_enabled) no longer silences it: a salon
            // with that switch off left its customers with no confirmation/cancel push at all.
            if (prefPush) {
                if (customerPush != null) customerPush.booking(event, settingsBusinessId, subject, body);
                else if (settingsBusinessId == null || notificationSettings.isChannelEnabled(settingsBusinessId, "push")) {
                    pushToDevices(event.clientEmail(), subject, body);
                }
            }
            if (prefSms && (settingsBusinessId == null || notificationSettings.isChannelEnabled(settingsBusinessId, "sms"))) {
                sendSmsIfAllowed(event.clientEmail(), event.clientPhone(), body, settingsBusinessId, event.bookingId());
            }
        }

        if (!prefEmail) return new NotificationResult(true, "Email switched off by the customer");

        NotificationLog logEntry = new NotificationLog();
        logEntry.setBookingId(event.bookingId());
        logEntry.setRecipientEmail(event.clientEmail());
        // #214/#287: the DB row still doesn't persist the phone (the #202 purge exists
        // to minimise stored PII) — the SMS send above uses event.clientPhone()
        // directly, never anything read back out of notification_log.
        logEntry.setType(event.eventType());
        logEntry.setSubject(subject);
        // The HTML is rendered now, while the booking and the recipient's language are known,
        // and travels with the text in the same column (EmailEnvelope) to the sender and retries.
        logEntry.setBody(packed(subject, body, () -> templateService.renderBooking(event, subject, body)));

        if (!emailEnabled) {
            log.info("Email disabled. Would send '{}' to {}", subject, com.booksy.platform.LogMask.email(event.clientEmail()));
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

    /** A notification that did not go by email still gets its notification_log row (channel PUSH), which also dedups it. */
    private void logNonEmail(Long bookingId, String recipient, String type, String subject, String channel) {
        try {
            NotificationLog l = new NotificationLog();
            l.setBookingId(bookingId);
            l.setRecipientEmail(recipient);
            l.setType(type == null ? "UNKNOWN" : type);
            l.setSubject(subject);
            l.setStatus("SENT");
            l.setChannel(channel == null ? "PUSH" : channel.toUpperCase(java.util.Locale.ROOT));
            logRepository.save(l);
        } catch (Exception ex) {
            log.warn("Could not log {} notification for booking {}: {}", channel, bookingId, ex.toString());
        }
    }

    /**
     * LR-01: the salon hears about a customer's own booking, cancellation or reschedule by
     * email — owner, plus the booked staff member when that is a different address. A
     * multi-service visit gets one email listing every service (same lock + settle + log
     * check as the customer's confirmation). The salon can switch these off (salon_alerts).
     */
    public NotificationResult sendSalonAlert(com.booksy.notification.api.SalonBookingAlert a) {
        return sendSalonAlert(a, java.util.Set.of());
    }

    /** {@code pushed}: recipients (lower-case e-mails) whose phone already took this alert as a push; they get no email. */
    public NotificationResult sendSalonAlert(com.booksy.notification.api.SalonBookingAlert a, java.util.Set<String> pushed) {
        this.salonAlertPushed.set(pushed == null ? java.util.Set.of() : pushed);
        try {
            return sendSalonAlertInner(a);
        } finally {
            this.salonAlertPushed.remove();
        }
    }

    private final ThreadLocal<java.util.Set<String>> salonAlertPushed = ThreadLocal.withInitial(java.util.Set::of);

    private NotificationResult sendSalonAlertInner(com.booksy.notification.api.SalonBookingAlert a) {
        String kind = a.kind() == null ? com.booksy.notification.api.SalonBookingAlert.NEW : a.kind();
        String type = "SALON_" + kind;
        if (!notificationSettings.isEnabled(a.businessId(), "SALON_ALERT")) {
            log.info("{} for booking {} suppressed by business {} settings", type, a.bookingId(), a.businessId());
            return new NotificationResult(true, "Disabled by business settings");
        }
        boolean reschedule = com.booksy.notification.api.SalonBookingAlert.RESCHEDULED.equals(kind);
        boolean cancel = com.booksy.notification.api.SalonBookingAlert.CANCELLED.equals(kind);
        boolean late = com.booksy.notification.api.SalonBookingAlert.LATE.equals(kind);
        boolean isNew = !reschedule && !cancel && !late;   // PENDING (manual confirmation) reads as a new booking
        // A late note is about this one booking and its minutes; never folded into a visit mail.
        String visitId = reschedule || late ? null : visitIdOf(a.bookingId());
        if (visitId == null) {
            // Review R-2: a booking rolled back (deleted) or cancelled before this ran is no news.
            if (isNew && !bookingStillStands(a.bookingId())) return new NotificationResult(true, "Booking gone");
            return sendSalonAlertOne(a, type, a.serviceName(), a.start(), a.end(), a.price());
        }
        if (visitLocks.size() > 1000) visitLocks.clear();
        synchronized (visitLocks.computeIfAbsent("salon:" + visitId, k -> new Object())) {
            // Review R-3: a cancellation is "already told" only when an earlier visit email went
            // out after THIS service was cancelled; a later, separate cancellation is news.
            boolean told = cancel ? salonCancelAlreadyCovered(visitId, a.bookingId()) : visitAlreadyNotified(visitId, type);
            if (told) {
                log.info("{} for visit {} already sent — skipping booking {}", type, visitId, a.bookingId());
                return new NotificationResult(true, "Duplicate visit notification suppressed");
            }
            if (visitSettleMs > 0) {
                try {
                    Thread.sleep(visitSettleMs);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                }
            }
            java.util.List<VisitRow> rows = visitRows(visitId);
            // Review R-4: rows unreadable — still tell the salon about this one booking.
            if (rows == null) return sendSalonAlertOne(a, type, a.serviceName(), a.start(), a.end(), a.price());
            java.util.List<VisitRow> counted = rows.stream()
                    .filter(r -> cancel == "CANCELLED".equalsIgnoreCase(r.status())).toList();
            // Review R-2: a web cart that failed halfway deletes its rows — nothing new to report.
            if (isNew && (counted.isEmpty() || !bookingStillStands(a.bookingId()))) {
                log.info("{} for visit {} skipped: the visit was rolled back", type, visitId);
                return new NotificationResult(true, "Visit rolled back");
            }
            if (counted.size() < 2) return sendSalonAlertOne(a, type, a.serviceName(), a.start(), a.end(), a.price());
            java.time.LocalTime start = counted.stream().map(VisitRow::start).filter(java.util.Objects::nonNull)
                    .min(java.util.Comparator.naturalOrder()).orElse(a.start());
            java.time.LocalTime end = counted.stream().map(VisitRow::end).filter(java.util.Objects::nonNull)
                    .max(java.util.Comparator.naturalOrder()).orElse(a.end());
            java.math.BigDecimal total = counted.stream().allMatch(r -> r.price() != null)
                    ? counted.stream().map(VisitRow::price).reduce(java.math.BigDecimal.ZERO, java.math.BigDecimal::add)
                    : a.price();
            return sendSalonAlertOne(a, type, String.join(" + ", counted.stream().map(VisitRow::service).toList()),
                    start, end, total);
        }
    }

    /** The booking still exists and is not cancelled. */
    private boolean bookingStillStands(Long bookingId) {
        if (bookingId == null) return true;
        try {
            java.util.List<String> st = jdbc.queryForList("SELECT status FROM appointments WHERE id = ?", String.class, bookingId);
            return !st.isEmpty() && !"CANCELLED".equalsIgnoreCase(st.get(0));
        } catch (Exception e) {
            return true; // unknown: send, as before
        }
    }

    /** A salon "cancelled" email for this visit was logged after this booking was cancelled. */
    private boolean salonCancelAlreadyCovered(String visitId, Long bookingId) {
        try {
            Long n = jdbc.queryForObject("SELECT COUNT(*) FROM notification_log n "
                    + "JOIN appointments v ON v.id = n.booking_id JOIN appointments me ON me.id = ? "
                    + "WHERE v.visit_id = ?::uuid AND n.type = 'SALON_CANCELLED' AND n.status <> 'FAILED' "
                    + "AND n.created_at >= COALESCE(me.cancelled_at, me.updated_at)",
                    Long.class, bookingId, visitId);
            return n != null && n > 0;
        } catch (Exception e) {
            return false;
        }
    }

    private NotificationResult sendSalonAlertOne(com.booksy.notification.api.SalonBookingAlert a, String type,
                                                 String services, java.time.LocalTime start, java.time.LocalTime end,
                                                 java.math.BigDecimal price) {
        // A double trigger for the same new booking or cancellation; a second reschedule is real news.
        if (!type.endsWith("RESCHEDULED") && !type.endsWith("LATE") && dedupWindowMinutes > 0
                && logRepository.countRecentSent(a.bookingId(), type,
                        java.time.LocalDateTime.now().minusMinutes(dedupWindowMinutes)) > 0) {
            return new NotificationResult(true, "Duplicate suppressed");
        }
        java.util.LinkedHashSet<String> to = new java.util.LinkedHashSet<>();
        try {
            for (String e : jdbc.queryForList("SELECT u.email FROM businesses b JOIN users u ON u.id = b.owner_id "
                    + "WHERE b.id = ?", String.class, a.businessId())) {
                if (e != null && !e.isBlank()) to.add(e.trim().toLowerCase(java.util.Locale.ROOT));
            }
            if (a.staffId() != null) {
                for (String e : jdbc.queryForList("SELECT email FROM staff WHERE id = ? AND business_id = ?",
                        String.class, a.staffId(), a.businessId())) {
                    if (NotificationSettingsService.validEmail(e == null ? null : e.trim())) {
                        to.add(e.trim().toLowerCase(java.util.Locale.ROOT));
                    }
                }
            }
        } catch (Exception ex) {
            log.warn("Salon alert recipients for business {} could not be read: {}", a.businessId(), ex.toString());
        }
        if (to.isEmpty()) return new NotificationResult(false, "No recipient email");
        String prefType = switch (a.kind() == null ? "NEW" : a.kind()) {
            case com.booksy.notification.api.SalonBookingAlert.CANCELLED -> com.booksy.notification.api.SalonPushApi.BOOKING_CANCELLED;
            case com.booksy.notification.api.SalonBookingAlert.RESCHEDULED -> com.booksy.notification.api.SalonPushApi.BOOKING_RESCHEDULED;
            case com.booksy.notification.api.SalonBookingAlert.LATE -> com.booksy.notification.api.SalonPushApi.BOOKING_LATE;
            default -> com.booksy.notification.api.SalonPushApi.BOOKING_NEW;
        };
        for (String email : to) {
            if (salonPrefs != null && !salonPrefs.emailAllowed(email, prefType)) continue;   // switched off by this person
            if (salonAlertPushed.get().contains(email)) {   // their phone already has it: push replaces email
                logNonEmail(a.bookingId(), email, type, type, "PUSH");
                continue;
            }
            if (policy != null && !policy.emailAllowed(a.businessId())) continue;   // the admin closed email for this salon
            EmailTemplateService.Rendered r = templateService.renderSalonAlert(email, a, services, start, end, price);
            NotificationLog logEntry = new NotificationLog();
            logEntry.setBookingId(a.bookingId());
            logEntry.setRecipientEmail(email);
            logEntry.setType(type);
            logEntry.setSubject(r.subject());
            logEntry.setBody(com.booksy.notification.email.EmailEnvelope.pack(r.text(), r.html(), null));
            if (!emailEnabled) {
                log.info("Email disabled. Would send '{}' to {}", r.subject(), com.booksy.platform.LogMask.email(email));
                logEntry.setStatus("SKIPPED");
                logRepository.save(logEntry);
                continue;
            }
            logEntry.setStatus("PENDING");
            logRepository.save(logEntry);
            sender.deliver(logEntry.getId());
        }
        return new NotificationResult(true, "Notification queued");
    }

    /** #279: a distinct, appointment-less notification — the waitlisted client has no booking yet. */
    public NotificationResult sendWaitlistNotification(com.booksy.notification.api.WaitlistNotification n) {
        if (com.booksy.notification.api.WaitlistNotification.SALON_JOINED.equals(n.kind())) {
            return sendWaitlistSalonAlert(n);
        }
        if (n.clientEmail() == null || n.clientEmail().isBlank()) {
            return new NotificationResult(false, "No recipient email");
        }
        EmailTemplateService.Rendered rendered = templateService.renderWaitlist(n);
        String subject = rendered.subject();
        String body = rendered.text();
        boolean v2 = n.kind() != null;   // the v2 text already carries the slot / preferences
        if (!v2 && n.offerNote() != null && !n.offerNote().isBlank()) body = body + "\n\n" + n.offerNote();

        String waitlistType = com.booksy.notification.api.WaitlistNotification.JOINED.equals(n.kind()) ? "WAITLIST_JOINED"
                : com.booksy.notification.api.WaitlistNotification.OFFER.equals(n.kind()) ? "WAITLIST_OFFER"
                : "WAITLIST_AVAILABLE";
        if (policy != null) {
            var channel = policy.resolve(n.businessId(), n.clientEmail(), NotificationChannelPolicy.Audience.CUSTOMER, waitlistType);
            if (channel == NotificationChannelPolicy.Channel.PUSH && customerPush != null
                    && customerPush.waitlist(n, subject, body)) {
                logNonEmail(null, n.clientEmail(), waitlistType, subject, "PUSH");
                return new NotificationResult(true, "Sent via push");
            }
            if (channel == null || !policy.emailAllowed(n.businessId())) {
                return new NotificationResult(true, "No channel allowed for this salon");
            }
        } else {
            if (customerPush != null) customerPush.waitlist(n, subject, body);
            else pushToDevices(n.clientEmail(), subject, body);
            // #287: this path sent email and push but not SMS, unlike sendBookingNotification.
            // A freed slot goes to whoever books it first, so the one message that most needs
            // to arrive immediately was the one missing its fastest channel. The "you joined"
            // confirmation is not urgent: no SMS for it.
            if (!com.booksy.notification.api.WaitlistNotification.JOINED.equals(n.kind())) {
                sendSmsIfAllowed(n.clientEmail(), n.clientPhone(), body, null, null);
            }
        }

        NotificationLog logEntry = new NotificationLog();
        logEntry.setRecipientEmail(n.clientEmail());
        logEntry.setType(com.booksy.notification.api.WaitlistNotification.JOINED.equals(n.kind()) ? "WAITLIST_JOINED"
                : com.booksy.notification.api.WaitlistNotification.OFFER.equals(n.kind()) ? "WAITLIST_OFFER"
                : "WAITLIST_AVAILABLE");
        logEntry.setSubject(subject);
        logEntry.setBody(com.booksy.notification.email.EmailEnvelope.pack(body, rendered.html(), null));

        if (!emailEnabled) {
            log.info("Email disabled. Would send '{}' to {}", subject, com.booksy.platform.LogMask.email(n.clientEmail()));
            logEntry.setStatus("SKIPPED");
            logRepository.save(logEntry);
            return new NotificationResult(true, "Email disabled, logged only");
        }

        logEntry.setStatus("PENDING");
        logRepository.save(logEntry);
        sender.deliver(logEntry.getId());
        return new NotificationResult(true, "Notification queued");
    }

    /** Waitlist v2: the salon (owner, and the master asked for) hears that someone joined its waitlist. */
    private NotificationResult sendWaitlistSalonAlert(com.booksy.notification.api.WaitlistNotification n) {
        if (n.businessId() == null) return new NotificationResult(false, "No business");
        if (!notificationSettings.isEnabled(n.businessId(), "SALON_ALERT")) {
            return new NotificationResult(true, "Disabled by business settings");
        }
        java.util.LinkedHashSet<String> to = new java.util.LinkedHashSet<>();
        try {
            for (String e : jdbc.queryForList("SELECT u.email FROM businesses b JOIN users u ON u.id = b.owner_id "
                    + "WHERE b.id = ?", String.class, n.businessId())) {
                if (e != null && !e.isBlank()) to.add(e.trim().toLowerCase(java.util.Locale.ROOT));
            }
        } catch (Exception ex) {
            log.warn("Waitlist alert recipients for business {} could not be read: {}", n.businessId(), ex.toString());
        }
        if (to.isEmpty()) return new NotificationResult(false, "No recipient email");
        for (String email : to) {
            EmailTemplateService.Rendered r = templateService.renderWaitlistSalon(email, n, n.businessId());
            NotificationLog logEntry = new NotificationLog();
            logEntry.setRecipientEmail(email);
            logEntry.setType("SALON_WAITLIST");
            logEntry.setSubject(r.subject());
            logEntry.setBody(com.booksy.notification.email.EmailEnvelope.pack(r.text(), r.html(), null));
            if (!emailEnabled) {
                logEntry.setStatus("SKIPPED");
                logRepository.save(logEntry);
                continue;
            }
            logEntry.setStatus("PENDING");
            logRepository.save(logEntry);
            sender.deliver(logEntry.getId());
        }
        return new NotificationResult(true, "Notification queued");
    }

    /** Text plus rendered HTML; a rendering failure falls back to the text-only email, never to no email. */
    private String packed(String subject, String body, java.util.function.Supplier<EmailTemplateService.Rendered> render) {
        try {
            EmailTemplateService.Rendered r = render.get();
            return com.booksy.notification.email.EmailEnvelope.pack(body, r.html(), r.ics());
        } catch (Exception ex) {
            log.warn("Could not render HTML for '{}': {}", subject, ex.toString());
            return body;
        }
    }

    /** #305: fan out to every active device the recipient has registered. Never throws —
     * a missing/absent registration (the common case today) is simply a no-op. */
    private void pushToDevices(String recipientEmail, String title, String body) {
        if (recipientEmail == null || recipientEmail.isBlank()) return;
        for (var device : deviceTokenRepository.findByOwnerEmailAndActiveTrue(recipientEmail)) {
            if ("BUSINESS".equals(device.getApp())) continue;   // a client's push is for their customer devices only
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
    private void sendSmsIfAllowed(String recipientEmail, String phone, String body, Long businessId, Long bookingId) {
        if (phone == null || phone.isBlank()) return;
        // SMS does not exist yet: only the platform switch (admin, notify.sms_enabled) opens it, never a salon.
        if (policy != null && !(businessId == null ? policy.platformAllows(NotificationChannelPolicy.Channel.SMS)
                : policy.smsAllowed(businessId))) return;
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
            log.info("SMS suppressed for {}: opted out via allow_sms_notifications", com.booksy.platform.LogMask.email(recipientEmail));
            return;
        }
        // The chosen provider (admin: test sink or an HTTP gateway) takes it, debits the salon's
        // balance per segment and honours STOP; with none chosen the legacy Twilio sender stays as it was.
        if (smsGateway != null && smsGateway.available()) {
            smsGateway.send(businessId, "BOOKING", phone, body, bookingId);
            return;
        }
        smsSender.send(phone, body);
    }

    /** #212: re-send notifications that failed transiently, up to a per-row attempt cap. */
    @org.springframework.scheduling.annotation.Scheduled(cron = "${notification.retry-cron:0 */5 * * * *}")
    @net.javacrumbs.shedlock.spring.annotation.SchedulerLock(name = "notificationRetry", lockAtMostFor = "PT10M", lockAtLeastFor = "PT1M")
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
