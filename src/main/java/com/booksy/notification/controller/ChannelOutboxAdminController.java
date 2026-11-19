package com.booksy.notification.controller;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.booksy.notification.channel.MessageOutbox;
import com.booksy.notification.channel.MessageText;
import com.booksy.notification.channel.MessagingSettings;
import com.booksy.notification.channel.Phones;
import com.booksy.notification.channel.SmsGateway;
import com.booksy.notification.channel.WhatsAppGateway;

/** Admin "Test outbox": what the test sink received, the state of the providers, and two safe test actions. */
@RestController
@RequestMapping("/api/admin/messaging")
@PreAuthorize("hasRole('ADMIN')")
public class ChannelOutboxAdminController {

    private final MessageOutbox outbox;
    private final MessagingSettings settings;
    private final SmsGateway sms;
    private final WhatsAppGateway whatsapp;

    public ChannelOutboxAdminController(MessageOutbox outbox, MessagingSettings settings, SmsGateway sms, WhatsAppGateway whatsapp) {
        this.outbox = outbox;
        this.settings = settings;
        this.sms = sms;
        this.whatsapp = whatsapp;
    }

    @GetMapping("/outbox")
    public List<Map<String, Object>> list(@RequestParam(required = false) String channel,
                                          @RequestParam(required = false) Long businessId,
                                          @RequestParam(defaultValue = "100") int limit) {
        return outbox.recent(businessId, channel, limit);
    }

    /** Provider choice and whether each is ready; never a key. */
    @GetMapping("/status")
    public Map<String, Object> status() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("smsProvider", settings.smsProvider());
        out.put("smsReady", sms.available());
        out.put("whatsappProvider", settings.whatsappProvider());
        out.put("whatsappReady", whatsapp.available());
        out.put("aiKeySet", !settings.get("ai.anthropic_api_key").isBlank());
        return out;
    }

    /** Puts a message in the outbox as the test sink would; nothing is ever sent, whatever provider is chosen. */
    @PostMapping("/test-message")
    public ResponseEntity<Map<String, Object>> testMessage(@RequestBody Map<String, String> body) {
        String channel = "WHATSAPP".equalsIgnoreCase(body.get("channel")) ? "WHATSAPP" : "SMS";
        String digits = Phones.digits(body.get("phone"));
        String text = body.get("text") == null ? "" : body.get("text");
        if (digits == null || text.isBlank()) return ResponseEntity.badRequest().body(Map.of("error", "phone and text are required"));
        MessageText.Analysis a = MessageText.analyse(text);
        outbox.record(null, channel, "test", "TEST", digits, text, null, null, a.encoding(), a.segments(), "SENT", null, null);
        return ResponseEntity.ok(Map.of("segments", a.segments(), "encoding", a.encoding()));
    }

    /** Pretends the number replied with this text (STOP / START), the way the provider's callback would. */
    @PostMapping("/simulate-inbound")
    public Map<String, Object> inbound(@RequestBody Map<String, String> body) {
        return SmsInboundController.handle(sms, body.get("phone"), body.get("text"));
    }
}
