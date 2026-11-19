package com.booksy.notification.channel;

import java.util.List;

import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** Template messages on WhatsApp: provider from the admin (off, test, cloud), one message from the salon's WHATSAPP balance each. */
@Service
@Slf4j
public class WhatsAppGateway {

    public enum Outcome { SENT, FAILED, NO_BALANCE, NOT_CONFIGURED, INVALID_PHONE }

    public record Result(Outcome outcome, String detail) {
        public boolean sent() { return outcome == Outcome.SENT; }
    }

    private final JdbcTemplate jdbc;
    private final MessagingSettings settings;
    private final MessageOutbox outbox;
    private final List<WhatsAppProvider> providers;

    public WhatsAppGateway(JdbcTemplate jdbc, MessagingSettings settings, MessageOutbox outbox, List<WhatsAppProvider> providers) {
        this.jdbc = jdbc;
        this.settings = settings;
        this.outbox = outbox;
        this.providers = providers;
    }

    private WhatsAppProvider active() {
        String id = settings.whatsappProvider();
        return providers.stream().filter(p -> p.id().equals(id) && p.configured()).findFirst().orElse(null);
    }

    public boolean available() {
        return active() != null;
    }

    public String templateName() {
        String t = settings.get("whatsapp.reminder_template");
        return t.isBlank() ? MessageTemplates.REMINDER : t;
    }

    public int balance(long businessId) {
        try {
            List<Integer> b = jdbc.queryForList("SELECT balance FROM message_balances WHERE business_id = ? AND channel = 'WHATSAPP'",
                    Integer.class, businessId);
            return b.isEmpty() ? 0 : b.get(0);
        } catch (Exception e) {
            return 0;
        }
    }

    public Result sendTemplate(Long businessId, String kind, String phone, String lang, List<String> params, Long bookingId) {
        String digits = Phones.digits(phone);
        if (digits == null) return new Result(Outcome.INVALID_PHONE, "No usable phone number");
        WhatsAppProvider provider = active();
        if (provider == null) return new Result(Outcome.NOT_CONFIGURED, "WhatsApp is not set up");
        String template = templateName();
        String l = MessageTemplates.lang(lang);
        String text = MessageTemplates.render(l, params);
        String shown = "test".equals(provider.id()) ? digits : Phones.mask(digits);
        String joined = String.join(" | ", params);
        if (businessId != null && jdbc.update("UPDATE message_balances SET balance = balance - 1, updated_at = NOW() "
                + "WHERE business_id = ? AND channel = 'WHATSAPP' AND balance >= 1", businessId) != 1) {
            outbox.record(businessId, "WHATSAPP", provider.id(), kind, shown, text, template, joined, null, 1, "BLOCKED",
                    "Message balance is too low", bookingId);
            return new Result(Outcome.NO_BALANCE, "Message balance is too low");
        }
        Delivery d = provider.send(digits, template, l, params);
        if (!d.ok()) {
            if (businessId != null) {
                jdbc.update("UPDATE message_balances SET balance = balance + 1, updated_at = NOW() WHERE business_id = ? AND channel = 'WHATSAPP'", businessId);
            }
            outbox.record(businessId, "WHATSAPP", provider.id(), kind, shown, text, template, joined, null, 1, "FAILED", d.error(), bookingId);
            return new Result(Outcome.FAILED, d.error());
        }
        outbox.record(businessId, "WHATSAPP", provider.id(), kind, shown, text, template, joined, null, 1, "SENT", null, bookingId);
        return new Result(Outcome.SENT, null);
    }
}
