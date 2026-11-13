package com.booksy.notification.service;

import java.util.List;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import com.booksy.notification.api.PlatformMessageApi;

/**
 * Platform broadcasts, through the same log and the same senders as everything else.
 *
 * Each recipient gets its own {@code notification_log} row before anything is sent, so a
 * broadcast that dies halfway leaves a record of exactly who was reached — which is the
 * first question asked when one goes wrong, and the one an in-memory loop cannot answer.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class PlatformMessageApiImpl implements PlatformMessageApi {

    private final JdbcTemplate jdbc;
    private final NotificationSender sender;
    private final PushNotificationSender pushSender;
    private final SmsNotificationSender smsSender;

    @Override
    public int broadcastEmail(List<String> recipientEmails, String subject, String body) {
        if (recipientEmails == null || recipientEmails.isEmpty()) return 0;
        int queued = 0;
        for (String email : recipientEmails) {
            if (email == null || email.isBlank() || email.contains("@booqi.invalid")) continue;
            try {
                Long id = jdbc.queryForObject(
                        "INSERT INTO notification_log (recipient_email, type, status, subject, body) "
                        + "VALUES (?, 'PLATFORM_BROADCAST', 'PENDING', ?, ?) RETURNING id",
                        Long.class, email.trim(), subject, body);
                if (id != null) {
                    sender.deliver(id);
                    queued++;
                }
            } catch (Exception e) {
                // One bad address must not stop the other four thousand.
                log.warn("Could not queue broadcast to {}: {}", email, e.toString());
            }
        }
        return queued;
    }

    @Override
    public boolean sendSms(String phone, String body) {
        if (phone == null || phone.isBlank() || !smsSender.isConfigured()) return false;
        smsSender.send(phone.trim(), body);
        return true;
    }

    @Override
    public int broadcastPush(List<String> ownerEmails, String title, String body) {
        if (ownerEmails == null || ownerEmails.isEmpty()) return 0;
        int pushed = 0;
        for (String ownerEmail : ownerEmails) {
            if (ownerEmail == null || ownerEmail.isBlank()) continue;
            List<String> tokens;
            try {
                tokens = jdbc.queryForList(
                        "SELECT token FROM device_tokens WHERE LOWER(owner_email) = LOWER(?) AND active",
                        String.class, ownerEmail.trim());
            } catch (Exception e) {
                log.warn("Could not read device tokens for {}: {}", ownerEmail, e.toString());
                continue;
            }
            for (String token : tokens) {
                pushSender.send(token, title, body);
                pushed++;
            }
        }
        return pushed;
    }
}
