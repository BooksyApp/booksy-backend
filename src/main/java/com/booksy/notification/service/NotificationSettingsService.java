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

    private static final Map<String, String> COLUMN_FOR_EVENT = Map.ofEntries(
            Map.entry("SALON_ALERT", "salon_alerts"),
            Map.entry("BOOKING_CONFIRMED", "email_confirmation"),
            Map.entry("BOOKING_REMINDER", "email_reminder"),
            Map.entry("BOOKING_CANCELLED", "email_cancellation"),
            Map.entry("BOOKING_PENDING", "email_confirmation"),
            Map.entry("BOOKING_DECLINED", "email_cancellation"),
            Map.entry("BOOKING_RESCHEDULED", "email_reschedule"),
            Map.entry("BOOKING_VISIT_CHANGED", "email_cancellation"),
            Map.entry("BOOKING_UPDATED", "email_reschedule"),
            Map.entry("WAITLIST_SLOT", "email_waitlist"),
            Map.entry("REVIEW_REQUEST", "email_review_request"),
            // A salon cannot switch this one off. "Your payment did not go through and
            // your slot is being held" is not marketing; it is the only thing standing
            // between the customer and losing the appointment.
            Map.entry("PAYMENT_FAILED", "email_confirmation"));


    private final JdbcTemplate jdbc;

    // Whether the deployment has a provider at all. A switch the salon can turn on while
    // nothing is configured behind it is exactly the kind of dead control this replaces.
    @org.springframework.beans.factory.annotation.Value("${notification.sms.enabled:false}")
    private boolean smsChannelConfigured;

    @org.springframework.beans.factory.annotation.Value("${notification.push.enabled:false}")
    private boolean pushChannelConfigured;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.booksy.notification.channel.SmsGateway smsGateway;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.booksy.notification.channel.WhatsAppGateway whatsappGateway;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.booksy.notification.channel.MessagingSettings messagingSettings;

    /** The AI receptionist is offered only with a key entered in the admin and the platform switch on. */
    private boolean aiConfigured() {
        return messagingSettings != null && !messagingSettings.get("ai.anthropic_api_key").isBlank()
                && !"false".equalsIgnoreCase(messagingSettings.get("ai.enabled"));
    }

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

    /**
     * Whether the salon lets booking messages go out on {@code channel} ("sms" or "push").
     * A salon that has never saved its settings keeps what it had before the switches
     * existed (allowed); once it has saved, its switch decides. The platform-level channel
     * flags still apply on top, in the senders.
     */
    public boolean isChannelEnabled(long businessId, String channel) {
        if (policy != null) {
            // The salon's saved switches no longer decide anything: the admin's set does.
            var allowed = policy.allowedChannels(businessId);
            return switch (channel == null ? "" : channel) {
                case "sms" -> allowed.contains(NotificationChannelPolicy.Channel.SMS);
                case "whatsapp" -> allowed.contains(NotificationChannelPolicy.Channel.WHATSAPP);
                case "push" -> allowed.contains(NotificationChannelPolicy.Channel.PUSH);
                default -> true;
            };
        }
        String column = "sms".equals(channel) ? "sms_enabled" : "push".equals(channel) ? "push_enabled"
                : "whatsapp".equals(channel) ? "whatsapp_enabled" : null;
        if (column == null) return true;
        // WhatsApp is new and costs balance: only a salon that turned it on gets it.
        boolean unsetDefault = !"whatsapp".equals(channel);
        try {
            List<Boolean> rows = jdbc.queryForList(
                    "SELECT " + column + " FROM business_notification_settings WHERE business_id = ?",
                    Boolean.class, businessId);
            return rows.isEmpty() ? unsetDefault : !Boolean.FALSE.equals(rows.get(0));
        } catch (Exception e) {
            log.warn("Channel settings lookup failed for business {}: {}", businessId, e.toString());
            return true;
        }
    }

    /** The salon's reminder channel order, as saved (the default when it never chose). */
    public String channelOrder(long businessId) {
        try {
            List<String> rows = jdbc.queryForList("SELECT channel_order FROM business_notification_settings WHERE business_id = ?",
                    String.class, businessId);
            return rows.isEmpty() || rows.get(0) == null ? com.booksy.notification.channel.ReminderRouter.DEFAULT_ORDER : rows.get(0);
        } catch (Exception e) {
            return com.booksy.notification.channel.ReminderRouter.DEFAULT_ORDER;
        }
    }

    /** Who a booking email appears to come from, and where replies go. */
    public record EmailIdentity(String displayName, String replyTo) {}

    private static final java.util.regex.Pattern EMAIL = java.util.regex.Pattern.compile("^[^@\\s<>]+@[^@\\s<>]+\\.[^@\\s<>]+$");

    static boolean validEmail(String s) {
        return s != null && s.length() <= 254 && EMAIL.matcher(s).matches();
    }

    /** One line, no header-injection characters. */
    static String oneLine(String s) {
        return s == null ? "" : s.replaceAll("[\\r\\n<>\"]", " ").trim();
    }

    /**
     * The sender's display name and Reply-To for a booking's email. The address itself is
     * always the platform's verified one (SPF/DKIM); only the name changes. Defaults to
     * "<salon name> via booqi". Empty when the booking or salon cannot be found.
     */
    public java.util.Optional<EmailIdentity> emailIdentityForBooking(Long bookingId) {
        if (bookingId == null) return java.util.Optional.empty();
        try {
            List<Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT b.name, s.sender_name, s.reply_to FROM appointments a "
                    + "JOIN businesses b ON b.id = a.business_id "
                    + "LEFT JOIN business_notification_settings s ON s.business_id = b.id WHERE a.id = ?",
                    bookingId);
            if (rows.isEmpty()) return java.util.Optional.empty();
            return java.util.Optional.of(identityOf((String) rows.get(0).get("name"),
                    (String) rows.get(0).get("sender_name"), (String) rows.get(0).get("reply_to")));
        } catch (Exception e) {
            return java.util.Optional.empty();
        }
    }

    /**
     * LR-01: an alert to the salon comes from "booqi" (not "<salon> via booqi" to itself) and a
     * reply goes to the customer who booked, when the booking has a valid address.
     */
    public java.util.Optional<EmailIdentity> salonAlertIdentity(Long bookingId) {
        String client = null;
        if (bookingId != null) {
            try {
                List<String> rows = jdbc.queryForList("SELECT client_email FROM appointments WHERE id = ?",
                        String.class, bookingId);
                client = rows.isEmpty() || rows.get(0) == null ? null : rows.get(0).trim();
            } catch (Exception e) {
                client = null;
            }
        }
        return java.util.Optional.of(new EmailIdentity("booqi", validEmail(client) ? client : null));
    }

    static EmailIdentity identityOf(String businessName, String senderName, String replyTo) {
        String from = oneLine(senderName);
        if (from.isEmpty()) {
            String salon = oneLine(businessName);
            from = salon.isEmpty() ? "booqi" : salon + " via booqi";
        }
        return new EmailIdentity(from, validEmail(replyTo == null ? null : replyTo.trim()) ? replyTo.trim() : null);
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

    /** Admin-controlled channel policy; absent in unit tests (then the platform default applies). */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private NotificationChannelPolicy policy;

    /**
     * Current settings as they are in effect: the salon's own preferences (events, reminder timing, sender
     * identity) plus the channels the admin allows for it, read-only ({@code channelsManagedByAdmin}).
     */
    public Map<String, Object> get(long businessId) {
        Map<String, Object> out = raw(businessId);
        java.util.Set<NotificationChannelPolicy.Channel> allowed = policy == null
                ? java.util.EnumSet.of(NotificationChannelPolicy.Channel.EMAIL, NotificationChannelPolicy.Channel.PUSH)
                : policy.allowedChannels(businessId);
        boolean sms = allowed.contains(NotificationChannelPolicy.Channel.SMS);
        boolean wa = allowed.contains(NotificationChannelPolicy.Channel.WHATSAPP);
        // What is in effect, not what the salon once saved: salons cannot switch channels any more.
        out.put("smsEnabled", sms);
        out.put("pushEnabled", allowed.contains(NotificationChannelPolicy.Channel.PUSH));
        out.put("whatsappEnabled", wa);
        out.put("emailEnabled", allowed.contains(NotificationChannelPolicy.Channel.EMAIL));
        out.put("smsAvailable", sms && Boolean.TRUE.equals(out.get("smsAvailable")));
        out.put("whatsappAvailable", wa && Boolean.TRUE.equals(out.get("whatsappAvailable")));
        java.util.List<String> eff = new java.util.ArrayList<>();
        for (NotificationChannelPolicy.Channel c : NotificationChannelPolicy.Channel.values()) {
            if (allowed.contains(c)) eff.add(c.name());
        }
        out.put("effectiveChannels", eff);
        out.put("channelsManagedByAdmin", true);
        // Push first for people with the app, then email; the salon's saved order no longer applies.
        out.put("channelOrder", String.join(",", eff.stream().map(c -> c.toLowerCase(java.util.Locale.ROOT))
                .sorted(java.util.Comparator.comparingInt(c -> java.util.List.of("push", "whatsapp", "sms", "email").indexOf(c))).toList()));
        return out;
    }

    /** The stored row with defaults filled in for a business that has never saved any. */
    private Map<String, Object> raw(long businessId) {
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
        out.put("salonAlerts", bool(r.get("salon_alerts"), true));
        out.put("reminderHoursBefore", r.get("reminder_hours_before") == null
                ? 24 : ((Number) r.get("reminder_hours_before")).intValue());
        out.put("smsEnabled", bool(r.get("sms_enabled"), false));
        out.put("pushEnabled", bool(r.get("push_enabled"), false));
        out.put("whatsappEnabled", bool(r.get("whatsapp_enabled"), false));
        out.put("channelOrder", String.join(",", com.booksy.notification.channel.ReminderRouter.parseOrder(
                r.get("channel_order") == null ? null : String.valueOf(r.get("channel_order")))));
        out.put("aiReceptionistEnabled", bool(r.get("ai_receptionist_enabled"), false));
        out.put("senderName", r.get("sender_name"));
        out.put("replyTo", r.get("reply_to"));
        // Whether this deployment has a provider behind the channel, so the screen can say
        // "not configured" instead of offering a switch that does nothing.
        out.put("pushAvailable", pushChannelConfigured);
        // The channels with a provider chosen in the admin (test sink counts on staging).
        out.put("smsAvailable", smsChannelConfigured || (smsGateway != null && smsGateway.available()));
        out.put("whatsappAvailable", whatsappGateway != null && whatsappGateway.available());
        out.put("aiReceptionistAvailable", aiConfigured());
        return out;
    }

    @Transactional
    public Map<String, Object> save(long businessId, Map<String, Object> body) {
        String replyToIn = str(body.get("replyTo"));
        if (replyToIn != null && !replyToIn.isBlank() && !validEmail(replyToIn.trim())) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.BAD_REQUEST, "Reply-to must be a valid email address");
        }
        // Review R-9: a field the PUT leaves out keeps its saved value. Defaulting it (salonAlerts
        // to true, SMS to false...) silently undid a choice made on another screen or client.
        Map<String, Object> cur = raw(businessId);
        java.util.function.Function<String, Boolean> flag = k ->
                bool(body.containsKey(k) ? body.get(k) : cur.get(k), Boolean.TRUE.equals(cur.get(k)));
        jdbc.update(
                "INSERT INTO business_notification_settings (business_id, email_confirmation, email_reminder, "
                + "email_cancellation, email_reschedule, email_waitlist, email_review_request, "
                + "reminder_hours_before, sms_enabled, push_enabled, sender_name, reply_to, salon_alerts, whatsapp_enabled, "
                + "channel_order, ai_receptionist_enabled, updated_at) "
                + "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,now()) "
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
                + "reply_to = EXCLUDED.reply_to, salon_alerts = EXCLUDED.salon_alerts, "
                + "whatsapp_enabled = EXCLUDED.whatsapp_enabled, channel_order = EXCLUDED.channel_order, "
                + "ai_receptionist_enabled = EXCLUDED.ai_receptionist_enabled, updated_at = now()",
                businessId,
                flag.apply("emailConfirmation"),
                flag.apply("emailReminder"),
                flag.apply("emailCancellation"),
                flag.apply("emailReschedule"),
                flag.apply("emailWaitlist"),
                flag.apply("emailReviewRequest"),
                hours(body.containsKey("reminderHoursBefore") ? body.get("reminderHoursBefore") : cur.get("reminderHoursBefore")),
                false,   // channels belong to the platform admin: a salon's SMS switch is ignored
                Boolean.TRUE.equals(cur.get("pushEnabled")),   // kept, not read from the body
                str(body.containsKey("senderName") ? body.get("senderName") : cur.get("senderName")),
                str(body.containsKey("replyTo") ? body.get("replyTo") : cur.get("replyTo")),
                flag.apply("salonAlerts"),
                false,   // WhatsApp too
                String.join(",", com.booksy.notification.channel.ReminderRouter.parseOrder(String.valueOf(cur.get("channelOrder")))),   // order is not the salon's to change
                flag.apply("aiReceptionistEnabled"));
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
