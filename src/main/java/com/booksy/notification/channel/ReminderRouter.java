package com.booksy.notification.channel;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import com.booksy.notification.dto.BookingNotificationEvent;
import com.booksy.notification.repository.DeviceTokenRepository;
import com.booksy.notification.service.NotificationSettingsService;
import com.booksy.notification.service.PushNotificationSender;

/**
 * A reminder reaches the client once, on the first channel that works, in the salon's own order
 * (default push, WhatsApp, SMS, email). A channel is passed over, with the reason recorded in
 * reminder_deliveries, when the client is not subscribed or has not consented, the salon switched
 * it off, no provider is set up, the message balance is empty, or the provider failed. Email is
 * asynchronous, so choosing it is the end of the line: the caller then queues the email as usual.
 * The unique index on reminder_deliveries(booking_id) where SENT is the dedupe.
 */
@Service
@Slf4j
public class ReminderRouter {

    public static final List<String> CHANNELS = List.of("push", "whatsapp", "sms", "email");
    public static final String DEFAULT_ORDER = "push,whatsapp,sms,email";

    /** chosen: the channel that took the reminder, or null when none did (or it was already sent). */
    public record Outcome(String chosen, boolean duplicate) {}

    private final JdbcTemplate jdbc;
    private final NotificationSettingsService settings;
    private final DeviceTokenRepository devices;
    private final PushNotificationSender push;
    private final SmsGateway sms;
    private final WhatsAppGateway whatsapp;
    private final com.booksy.notification.service.CustomerPush customerPush;

    @Value("${app.site-url:https://getbooqi.tech}")
    private String siteUrl;

    public ReminderRouter(JdbcTemplate jdbc, NotificationSettingsService settings, DeviceTokenRepository devices,
                          PushNotificationSender push, SmsGateway sms, WhatsAppGateway whatsapp,
                          com.booksy.notification.service.CustomerPush customerPush) {
        this.customerPush = customerPush;
        this.jdbc = jdbc;
        this.settings = settings;
        this.devices = devices;
        this.push = push;
        this.sms = sms;
        this.whatsapp = whatsapp;
    }

    /** "sms, push,push,bogus" becomes [sms, push]; nothing usable becomes the default order. */
    public static List<String> parseOrder(String raw) {
        Set<String> out = new LinkedHashSet<>();
        if (raw != null) {
            for (String s : raw.split("[,\\s]+")) {
                String c = s.trim().toLowerCase();
                if (CHANNELS.contains(c)) out.add(c);
            }
        }
        return out.isEmpty() ? parseOrder(DEFAULT_ORDER) : new ArrayList<>(out);
    }

    public Outcome route(BookingNotificationEvent e, long businessId, String pushTitle, String pushBody) {
        return route(e, businessId, pushTitle, pushBody, true, true, true);
    }

    /** The customer's own switches (email, push, sms) can take a channel out of the order. */
    public Outcome route(BookingNotificationEvent e, long businessId, String pushTitle, String pushBody,
                         boolean emailOk, boolean pushOk, boolean smsOk) {
        Long booking = e.bookingId();
        if (booking == null) return new Outcome(null, false);
        if (alreadySent(booking)) return new Outcome(null, true);
        for (String channel : parseOrder(settings.channelOrder(businessId))) {
            String why = null;
            boolean ok = false;
            switch (channel) {
                case "push" -> {
                    why = pushOk ? pushUnavailable(e, businessId) : "customer_off";
                    if (why == null) {
                        var m = com.booksy.notification.service.CustomerPush.bookingMsg(e);
                        push.sendToCustomer(e.clientEmail(), "bookings", m == null ? pushTitle : m.title(), m == null ? pushBody : m.body(),
                                pushTitle, pushBody, customerPush.data("BOOKING_REMINDER", booking, businessId, null));
                        customerPush.inbox(e.clientEmail(), "BOOKING_REMINDER", m == null ? pushTitle : m.title(), m == null ? pushBody : m.body(),
                                customerPush.data("BOOKING_REMINDER", booking, businessId, null), businessId);
                        ok = true;
                    }
                }
                case "whatsapp" -> {
                    why = smsOk ? phoneChannelUnavailable(e, businessId, "whatsapp") : "customer_off";
                    if (why == null && !whatsapp.available()) why = "not_configured";
                    if (why == null && whatsapp.balance(businessId) < 1) why = "no_balance";
                    if (why == null) {
                        var r = whatsapp.sendTemplate(businessId, "REMINDER", e.clientPhone(), e.locale(), params(e), booking);
                        ok = r.sent();
                        if (!ok) why = r.outcome() == WhatsAppGateway.Outcome.FAILED ? "provider_failed" : r.outcome().name().toLowerCase();
                    }
                }
                case "sms" -> {
                    why = smsOk ? phoneChannelUnavailable(e, businessId, "sms") : "customer_off";
                    if (why == null && !sms.available()) why = "not_configured";
                    String text = MessageTemplates.sms(MessageTemplates.lang(e.locale()), params(e));
                    if (why == null && sms.balance(businessId) < MessageText.analyse(text).segments()) why = "no_balance";
                    if (why == null) {
                        var r = sms.send(businessId, "REMINDER", e.clientPhone(), text, booking);
                        ok = r.sent();
                        if (!ok) why = r.outcome() == SmsGateway.Outcome.FAILED ? "provider_failed" : r.outcome().name().toLowerCase();
                    }
                }
                case "email" -> {
                    if (!emailOk) why = "customer_off";
                    else if (e.clientEmail() == null || e.clientEmail().isBlank()) why = "no_email";
                    else ok = true;
                }
                default -> why = "unknown";
            }
            if (ok) {
                if (!record(booking, channel, "SENT", null)) return new Outcome(null, true);   // a parallel path won
                return new Outcome(channel, false);
            }
            record(booking, channel, "provider_failed".equals(why) ? "FAILED" : "SKIPPED", why);
        }
        return new Outcome(null, false);
    }

    private String pushUnavailable(BookingNotificationEvent e, long businessId) {
        // The salon's push switch does not apply to the customer app: push is free and the customer opts in.
        if (e.clientEmail() == null || e.clientEmail().isBlank()) return "not_subscribed";
        var active = devices.findByOwnerEmailAndActiveTrue(e.clientEmail());
        boolean any = active.stream().anyMatch(push::canReach);
        return any ? null : "not_subscribed";
    }

    /** Why a phone channel cannot be used for this client, or null when it can. */
    private String phoneChannelUnavailable(BookingNotificationEvent e, long businessId, String channel) {
        if (!settings.isChannelEnabled(businessId, channel)) return "salon_off";
        String digits = Phones.digits(e.clientPhone());
        if (digits == null) return "no_phone";
        String column = "sms".equals(channel) ? "allow_sms_notifications" : "allow_whatsapp_notifications";
        Boolean consent = null;
        try {
            List<Boolean> rows = jdbc.queryForList("SELECT " + column + " FROM clients WHERE business_id = ? AND email = ? "
                    + "ORDER BY updated_at DESC LIMIT 1", Boolean.class, businessId, e.clientEmail());
            if (!rows.isEmpty()) consent = rows.get(0);
        } catch (Exception ex) {
            // no client row: default allowed, like the other booking messages
        }
        if (Boolean.FALSE.equals(consent)) return "no_consent";
        if ("sms".equals(channel) && sms.optedOut(digits)) return "no_consent";
        return null;
    }

    List<String> params(BookingNotificationEvent e) {
        String first = e.clientName() == null || e.clientName().isBlank() ? "" : e.clientName().trim().split("\\s+")[0];
        String link = siteUrl.replaceAll("/+$", "");
        try {
            List<String> pid = jdbc.queryForList("SELECT public_id::text FROM appointments WHERE id = ?", String.class, e.bookingId());
            if (!pid.isEmpty()) link += "/activity/" + pid.get(0);
        } catch (Exception ex) {
            // link stays the site root
        }
        String time = e.startTime() == null ? "" : e.startTime().length() >= 5 ? e.startTime().substring(0, 5) : e.startTime();
        return List.of(first, e.businessName() == null ? "" : e.businessName(), e.serviceName() == null ? "" : e.serviceName(),
                e.appointmentDate() == null ? "" : e.appointmentDate(), time, link);
    }

    private boolean alreadySent(long booking) {
        try {
            Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM reminder_deliveries WHERE booking_id = ? AND status = 'SENT'",
                    Integer.class, booking);
            return n != null && n > 0;
        } catch (Exception ex) {
            return false;
        }
    }

    /** False only when a SENT row already existed (the unique index refused ours). */
    private boolean record(long booking, String channel, String status, String reason) {
        try {
            return jdbc.update("INSERT INTO reminder_deliveries (booking_id, channel, status, reason) VALUES (?,?,?,?) ON CONFLICT DO NOTHING",
                    booking, channel, status, reason) == 1;
        } catch (Exception ex) {
            log.warn("Could not record reminder delivery: {}", ex.toString());
            return true;
        }
    }
}
