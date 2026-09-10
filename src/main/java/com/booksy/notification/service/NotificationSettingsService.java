package com.booksy.notification.service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.booksy.notification.api.NotificationSettingsApi;

/**
 * Per-business notification preferences.
 *
 * salon-hub's Setup listed Email, SMS and Push notifications with nothing behind them —
 * no table, no endpoint, no effect on what was sent. A salon that did not want a reminder
 * going out the day before had no way to say so.
 *
 * Defaults match the behaviour the app already had, so nothing changes for a salon until
 * it chooses something.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class NotificationSettingsService implements NotificationSettingsApi {

    private static final Map<String, String> COLUMN_FOR_EVENT = Map.of(
            "BOOKING_CONFIRMED", "email_confirmation",
            "BOOKING_REMINDER", "email_reminder",
            "BOOKING_CANCELLED", "email_cancellation",
            "BOOKING_RESCHEDULED", "email_reschedule",
            "BOOKING_UPDATED", "email_reschedule",
            "WAITLIST_SLOT", "email_waitlist",
            "REVIEW_REQUEST", "email_review_request",
            // A salon cannot switch this one off. "Your payment did not go through and
            // your slot is being held" is not marketing; it is the only thing standing
            // between the customer and losing the appointment.
            "PAYMENT_FAILED", "email_confirmation");

    private final JdbcTemplate jdbc;

    // Whether the deployment has a provider at all. A switch the salon can turn on while
    // nothing is configured behind it is exactly the kind of dead control this replaces.
    @org.springframework.beans.factory.annotation.Value("${notification.sms.enabled:false}")
    private boolean smsChannelConfigured;

    @org.springframework.beans.factory.annotation.Value("${notification.push.enabled:false}")
    private boolean pushChannelConfigured;

    @Override
    public boolean isEnabled(long businessId, String eventType) {
        String column = COLUMN_FOR_EVENT.get(eventType == null ? "" : eventType);
        // An event with no switch is one nobody has chosen to control; sending it is the
        // behaviour that existed before this table, and silence would be a regression.
        if (column == null) return true;
        try {
            List<Boolean> rows = jdbc.queryForList(
                    "SELECT " + column + " FROM business_notification_settings WHERE business_id = ?",
                    Boolean.class, businessId);
            return rows.isEmpty() || !Boolean.FALSE.equals(rows.get(0));
        } catch (Exception e) {
            // Failing open: a lookup error must not silence a booking confirmation.
            log.warn("Notification settings lookup failed for business {}: {}", businessId, e.toString());
            return true;
        }
    }

    @Override
    public int reminderHoursBefore(long businessId) {
        try {
            List<Integer> rows = jdbc.queryForList(
                    "SELECT reminder_hours_before FROM business_notification_settings WHERE business_id = ?",
                    Integer.class, businessId);
            return rows.isEmpty() || rows.get(0) == null ? 24 : rows.get(0);
        } catch (Exception e) {
            return 24;
        }
    }

    /** Current settings, with the defaults filled in for a business that has never saved any. */
    public Map<String, Object> get(long businessId) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT * FROM business_notification_settings WHERE business_id = ?", businessId);
        Map<String, Object> out = new LinkedHashMap<>();
        Map<String, Object> r = rows.isEmpty() ? Map.of() : rows.get(0);
        out.put("businessId", businessId);
        out.put("emailConfirmation", bool(r.get("email_confirmation"), true));
        out.put("emailReminder", bool(r.get("email_reminder"), true));
        out.put("emailCancellation", bool(r.get("email_cancellation"), true));
        out.put("emailReschedule", bool(r.get("email_reschedule"), true));
        out.put("emailWaitlist", bool(r.get("email_waitlist"), true));
        out.put("emailReviewRequest", bool(r.get("email_review_request"), true));
        out.put("reminderHoursBefore", r.get("reminder_hours_before") == null
                ? 24 : ((Number) r.get("reminder_hours_before")).intValue());
        out.put("smsEnabled", bool(r.get("sms_enabled"), false));
        out.put("pushEnabled", bool(r.get("push_enabled"), false));
        out.put("senderName", r.get("sender_name"));
        out.put("replyTo", r.get("reply_to"));
        // Whether this deployment has a provider behind the channel, so the screen can say
        // "not configured" instead of offering a switch that does nothing.
        out.put("smsAvailable", smsChannelConfigured);
        out.put("pushAvailable", pushChannelConfigured);
        return out;
    }

    @Transactional
    public Map<String, Object> save(long businessId, Map<String, Object> body) {
        jdbc.update(
                "INSERT INTO business_notification_settings (business_id, email_confirmation, email_reminder, "
                + "email_cancellation, email_reschedule, email_waitlist, email_review_request, "
                + "reminder_hours_before, sms_enabled, push_enabled, sender_name, reply_to, updated_at) "
                + "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,now()) "
                + "ON CONFLICT (business_id) DO UPDATE SET "
                + "email_confirmation = EXCLUDED.email_confirmation, "
                + "email_reminder = EXCLUDED.email_reminder, "
                + "email_cancellation = EXCLUDED.email_cancellation, "
                + "email_reschedule = EXCLUDED.email_reschedule, "
                + "email_waitlist = EXCLUDED.email_waitlist, "
                + "email_review_request = EXCLUDED.email_review_request, "
                + "reminder_hours_before = EXCLUDED.reminder_hours_before, "
                + "sms_enabled = EXCLUDED.sms_enabled, "
                + "push_enabled = EXCLUDED.push_enabled, "
                + "sender_name = EXCLUDED.sender_name, "
                + "reply_to = EXCLUDED.reply_to, updated_at = now()",
                businessId,
                bool(body.get("emailConfirmation"), true),
                bool(body.get("emailReminder"), true),
                bool(body.get("emailCancellation"), true),
                bool(body.get("emailReschedule"), true),
                bool(body.get("emailWaitlist"), true),
                bool(body.get("emailReviewRequest"), true),
                hours(body.get("reminderHoursBefore")),
                bool(body.get("smsEnabled"), false),
                bool(body.get("pushEnabled"), false),
                str(body.get("senderName")),
                str(body.get("replyTo")));
        return get(businessId);
    }

    private static boolean bool(Object v, boolean fallback) {
        return v instanceof Boolean b ? b : fallback;
    }

    private static int hours(Object v) {
        int h = v instanceof Number n ? n.intValue() : 24;
        // The column's CHECK would reject anything else; clamping gives a usable answer
        // instead of a 500 for a typo in a number field.
        return Math.max(1, Math.min(168, h));
    }

    private static String str(Object v) {
        String s = v == null ? null : String.valueOf(v).trim();
        return s == null || s.isEmpty() ? null : s;
    }
}
