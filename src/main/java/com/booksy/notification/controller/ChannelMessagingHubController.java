package com.booksy.notification.controller;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.booksy.notification.channel.MessageOutbox;
import com.booksy.notification.channel.MessageTemplates;
import com.booksy.notification.channel.MessageText;
import com.booksy.notification.channel.SmsGateway;
import com.booksy.notification.channel.WhatsAppGateway;

/** The salon panel's side of SMS and WhatsApp: length and cost before a campaign, the WhatsApp template, the message log. Tenant-checked by the path. */
@RestController
@RequestMapping("/api/businesses/{businessId}/messaging")
public class ChannelMessagingHubController {

    private final JdbcTemplate jdbc;
    private final SmsGateway sms;
    private final WhatsAppGateway whatsapp;
    private final MessageOutbox outbox;

    public ChannelMessagingHubController(JdbcTemplate jdbc, SmsGateway sms, WhatsAppGateway whatsapp, MessageOutbox outbox) {
        this.jdbc = jdbc;
        this.sms = sms;
        this.whatsapp = whatsapp;
        this.outbox = outbox;
    }

    public record EstimateRequest(String text, Integer recipients) {}

    /**
     * Segment counter and cost estimate for an SMS campaign. The text sent is "Salon: text Reply STOP to
     * opt out.", so the salon sees the real length. Cost is segments x recipients against the salon's
     * SMS balance; the money figure uses the cheapest active pack's unit price for its country.
     */
    @PostMapping("/sms-estimate")
    public Map<String, Object> estimate(@PathVariable long businessId, @RequestBody EstimateRequest body) {
        String salon = jdbc.queryForList("SELECT name FROM businesses WHERE id = ?", String.class, businessId)
                .stream().findFirst().orElse("");
        String wire = salon + ": " + (body.text() == null ? "" : body.text()) + " Reply STOP to opt out.";
        MessageText.Analysis own = MessageText.analyse(body.text());
        MessageText.Analysis full = MessageText.analyse(wire);
        int recipients = Math.max(0, body.recipients() == null ? 0 : body.recipients());
        long total = (long) full.segments() * recipients;
        int balance = sms.balance(businessId);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("encoding", own.encoding());
        out.put("characters", own.length());
        out.put("perSegment", own.perSegment());
        out.put("segmentsOfText", own.segments());
        out.put("segmentsPerMessage", full.segments());
        out.put("fullEncoding", full.encoding());
        out.put("recipients", recipients);
        out.put("totalSegments", total);
        out.put("balance", balance);
        out.put("balanceAfter", balance - total);
        out.put("enough", balance >= total);
        List<Map<String, Object>> packs = jdbc.queryForList(
                "SELECT p.price, p.currency, p.quantity FROM message_packs p JOIN businesses b ON b.country_code = p.country_code "
                + "WHERE b.id = ? AND p.channel = 'SMS' AND p.active AND p.quantity > 0 ORDER BY p.price / p.quantity LIMIT 1", businessId);
        if (!packs.isEmpty()) {
            BigDecimal unit = ((BigDecimal) packs.get(0).get("price"))
                    .divide(BigDecimal.valueOf(((Number) packs.get(0).get("quantity")).longValue()), 4, RoundingMode.HALF_UP);
            out.put("unitPrice", unit);
            out.put("currency", packs.get(0).get("currency"));
            out.put("estimatedCost", unit.multiply(BigDecimal.valueOf(total)).setScale(2, RoundingMode.HALF_UP));
        }
        return out;
    }

    /** The reminder template as submitted to WhatsApp and as a client sees it, in one language. */
    @GetMapping("/whatsapp-template")
    public Map<String, Object> template(@PathVariable long businessId, @RequestParam(defaultValue = "az") String lang) {
        String l = MessageTemplates.lang(lang);
        List<String> sample = MessageTemplates.sampleParams(l);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("name", whatsapp.templateName());
        out.put("language", l);
        out.put("body", MessageTemplates.whatsappBody(l));
        out.put("parameters", List.of("first name", "salon", "service", "date", "time", "manage link"));
        out.put("preview", MessageTemplates.render(l, sample));
        out.put("available", whatsapp.available());
        out.put("balance", whatsapp.balance(businessId));
        return out;
    }

    /** Messages sent for this salon, and which channel each booking reminder took or skipped (and why). */
    @GetMapping("/log")
    public Map<String, Object> log(@PathVariable long businessId, @RequestParam(defaultValue = "50") int limit) {
        Map<String, Object> out = new LinkedHashMap<>();
        List<Map<String, Object>> rows = outbox.recent(businessId, null, limit);
        // The salon sees its own clients' numbers masked, whatever the provider.
        for (Map<String, Object> r : rows) {
            Object rec = r.get("recipient");
            if (rec != null && !String.valueOf(rec).startsWith("***")) {
                String d = String.valueOf(rec);
                r.put("recipient", "***" + d.substring(Math.max(0, d.length() - 4)));
            }
            r.remove("business_id");
            r.remove("business_name");
        }
        out.put("messages", rows);
        out.put("reminders", jdbc.queryForList(
                "SELECT d.booking_id, d.channel, d.status, d.reason, d.created_at FROM reminder_deliveries d "
                + "JOIN appointments a ON a.id = d.booking_id WHERE a.business_id = ? ORDER BY d.id DESC LIMIT ?",
                businessId, Math.max(1, Math.min(limit, 200))));
        return out;
    }
}
