package com.booksy.notification.channel;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * WhatsApp Business Cloud API: POST graph.facebook.com/{version}/{phone-number-id}/messages with a
 * template message. Needs the phone number id and a token from the admin (write-only); until both
 * are entered it is not configured and never calls out. The template must be approved by Meta
 * under the name set in whatsapp.reminder_template, with one body parameter per placeholder.
 */
@Component
@Slf4j
public class CloudWhatsAppProvider implements WhatsAppProvider {

    private static final String API = "https://graph.facebook.com/v21.0/";

    private final MessagingSettings settings;
    private final ObjectMapper mapper = new ObjectMapper();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    public CloudWhatsAppProvider(MessagingSettings settings) {
        this.settings = settings;
    }

    @Override public String id() { return "cloud"; }

    @Override
    public boolean configured() {
        return settings.get("whatsapp.phone_number_id").matches("^[0-9]{5,30}$") && !settings.get("whatsapp.token").isBlank();
    }

    @Override
    public Delivery send(String toDigits, String templateName, String lang, List<String> params) {
        if (!configured()) return Delivery.failed("WhatsApp is not configured");
        try {
            List<Map<String, Object>> parameters = new ArrayList<>();
            for (String p : params) parameters.add(Map.of("type", "text", "text", p == null ? "" : p));
            Map<String, Object> template = new LinkedHashMap<>();
            template.put("name", templateName);
            template.put("language", Map.of("code", lang));
            template.put("components", List.of(Map.of("type", "body", "parameters", parameters)));
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("messaging_product", "whatsapp");
            body.put("to", toDigits);
            body.put("type", "template");
            body.put("template", template);
            HttpRequest req = HttpRequest.newBuilder(URI.create(API + settings.get("whatsapp.phone_number_id") + "/messages"))
                    .timeout(Duration.ofSeconds(10))
                    .header("Content-Type", "application/json")
                    .header("Authorization", "Bearer " + settings.get("whatsapp.token"))
                    .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body)))
                    .build();
            HttpResponse<Void> res = http.send(req, HttpResponse.BodyHandlers.discarding());
            if (res.statusCode() / 100 == 2) return Delivery.sent();
            return Delivery.failed("WhatsApp answered " + res.statusCode());
        } catch (Exception e) {
            log.warn("WhatsApp call failed: {}", e.toString());
            return Delivery.failed("WhatsApp unreachable");
        }
    }
}
