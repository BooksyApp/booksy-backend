package com.booksy.notification.channel;

import java.util.List;

import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * Every SMS goes through here: phone check, STOP list, segment count, the salon's prepaid balance
 * (debited per segment, refunded when the provider fails), the provider, and a row in the outbox.
 * Platform messages (no salon) skip the balance. The provider is the one chosen in the admin
 * (sms.provider: off, test, http); "off" never sends.
 */
@Service
@Slf4j
public class SmsGateway {

    public enum Outcome { SENT, FAILED, NO_BALANCE, OPTED_OUT, NOT_CONFIGURED, INVALID_PHONE }

    public record Result(Outcome outcome, int segments, String detail) {
        public boolean sent() { return outcome == Outcome.SENT; }
    }

    private final JdbcTemplate jdbc;
    private final MessagingSettings settings;
    private final MessageOutbox outbox;
    private final List<SmsProvider> providers;

    public SmsGateway(JdbcTemplate jdbc, MessagingSettings settings, MessageOutbox outbox, List<SmsProvider> providers) {
        this.jdbc = jdbc;
        this.settings = settings;
        this.outbox = outbox;
        this.providers = providers;
    }

    private SmsProvider active() {
        String id = settings.smsProvider();
        return providers.stream().filter(p -> p.id().equals(id) && p.configured()).findFirst().orElse(null);
    }

    /** A provider is chosen and has what it needs. */
    public boolean available() {
        return active() != null;
    }

    public boolean optedOut(String digits) {
        try {
            Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM sms_opt_outs WHERE phone_digits = ?", Integer.class, digits);
            return n != null && n > 0;
        } catch (Exception e) {
            return false;
        }
    }

    public int balance(long businessId) {
        try {
            List<Integer> b = jdbc.queryForList("SELECT balance FROM message_balances WHERE business_id = ? AND channel = 'SMS'",
                    Integer.class, businessId);
            return b.isEmpty() ? 0 : b.get(0);
        } catch (Exception e) {
            return 0;
        }
    }

    public Result send(Long businessId, String kind, String phone, String text, Long bookingId) {
        String digits = Phones.digits(phone);
        MessageText.Analysis a = MessageText.analyse(text);
        if (digits == null || a.segments() == 0) {
            return new Result(Outcome.INVALID_PHONE, 0, digits == null ? "No usable phone number" : "Empty text");
        }
        SmsProvider provider = active();
        if (provider == null) return new Result(Outcome.NOT_CONFIGURED, a.segments(), "SMS is not set up");
        boolean sink = "test".equals(provider.id());
        String shown = sink ? digits : Phones.mask(digits);
        if (optedOut(digits)) {
            outbox.record(businessId, "SMS", provider.id(), kind, shown, text, null, null, a.encoding(), a.segments(),
                    "BLOCKED", "Recipient replied STOP", bookingId);
            return new Result(Outcome.OPTED_OUT, a.segments(), "Recipient replied STOP");
        }
        if (businessId != null && !debit(businessId, a.segments())) {
            outbox.record(businessId, "SMS", provider.id(), kind, shown, text, null, null, a.encoding(), a.segments(),
                    "BLOCKED", "Message balance is too low", bookingId);
            return new Result(Outcome.NO_BALANCE, a.segments(), "Message balance is too low");
        }
        Delivery d = provider.send(digits, text, a);
        if (!d.ok()) {
            if (businessId != null) refund(businessId, a.segments());
            outbox.record(businessId, "SMS", provider.id(), kind, shown, text, null, null, a.encoding(), a.segments(),
                    "FAILED", d.error(), bookingId);
            return new Result(Outcome.FAILED, a.segments(), d.error());
        }
        outbox.record(businessId, "SMS", provider.id(), kind, shown, text, null, null, a.encoding(), a.segments(),
                "SENT", null, bookingId);
        return new Result(Outcome.SENT, a.segments(), null);
    }

    private boolean debit(long businessId, int segments) {
        return jdbc.update("UPDATE message_balances SET balance = balance - ?, updated_at = NOW() "
                + "WHERE business_id = ? AND channel = 'SMS' AND balance >= ?", segments, businessId, segments) == 1;
    }

    private void refund(long businessId, int segments) {
        jdbc.update("UPDATE message_balances SET balance = balance + ?, updated_at = NOW() "
                + "WHERE business_id = ? AND channel = 'SMS'", segments, businessId);
    }

    /** A STOP reply: no more SMS to this number, and every client with it loses SMS consent. */
    public int optOut(String phone, String source) {
        String digits = Phones.digits(phone);
        if (digits == null) return 0;
        jdbc.update("INSERT INTO sms_opt_outs (phone_digits, source) VALUES (?, ?) ON CONFLICT (phone_digits) DO NOTHING",
                digits, source);
        return jdbc.update("UPDATE clients SET allow_sms_notifications = FALSE, updated_at = NOW() WHERE phone IS NOT NULL "
                + "AND regexp_replace(phone, '[^0-9]', '', 'g') IN (?, ?)", digits, digits.startsWith("994") ? "0" + digits.substring(3) : digits);
    }

    /** START / BASLA: the number may be texted again (clients stay as they are; their consent is theirs to give). */
    public void optIn(String phone) {
        String digits = Phones.digits(phone);
        if (digits != null) jdbc.update("DELETE FROM sms_opt_outs WHERE phone_digits = ?", digits);
    }

    static final java.util.Set<String> STOP_WORDS = java.util.Set.of("STOP", "STOPP", "END", "CANCEL", "UNSUBSCRIBE",
            "QUIT", "DAYAN", "DAYANDIR", "СТОП", "ОТПИСКА");
    static final java.util.Set<String> START_WORDS = java.util.Set.of("START", "YES", "BASLA", "BAŞLA", "СТАРТ");

    /** "stop" in any case, alone or with punctuation. */
    public static boolean isStop(String text) {
        return text != null && STOP_WORDS.contains(clean(text));
    }

    public static boolean isStart(String text) {
        return text != null && START_WORDS.contains(clean(text));
    }

    private static String clean(String text) {
        return text.trim().replaceAll("[\\p{Punct}\\s]+", "").toUpperCase(java.util.Locale.ROOT);
    }
}
