package com.booksy.notification.controller;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.booksy.notification.channel.MessagingSettings;
import com.booksy.notification.channel.SmsGateway;

/**
 * The SMS provider's inbound callback: {from, text}. A STOP reply ends SMS to that number for every
 * salon; START lifts it. Authenticated by the shared secret in X-Booqi-Sms-Secret (admin setting
 * sms.inbound_secret, write-only); with no secret set the endpoint refuses everything.
 */
@RestController
@RequestMapping("/api/public/sms")
public class SmsInboundController {

    private final SmsGateway sms;
    private final MessagingSettings settings;

    public SmsInboundController(SmsGateway sms, MessagingSettings settings) {
        this.sms = sms;
        this.settings = settings;
    }

    @PostMapping("/inbound")
    public ResponseEntity<Void> inbound(@RequestHeader(value = "X-Booqi-Sms-Secret", required = false) String secret,
                                        @RequestBody Map<String, String> body) {
        String expected = settings.get("sms.inbound_secret");
        if (expected.isBlank() || secret == null
                || !MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8), secret.getBytes(StandardCharsets.UTF_8))) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }
        handle(sms, body.get("from"), body.get("text"));
        return ResponseEntity.noContent().build();
    }

    static Map<String, Object> handle(SmsGateway sms, String phone, String text) {
        if (SmsGateway.isStop(text)) {
            int clients = sms.optOut(phone, "STOP");
            return Map.of("action", "STOP", "clientsUpdated", clients);
        }
        if (SmsGateway.isStart(text)) {
            sms.optIn(phone);
            return Map.of("action", "START");
        }
        return Map.of("action", "IGNORED");
    }
}
