package com.booksy.notification.channel;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * Skeleton for an Azerbaijani SMS gateway that takes a JSON POST. Disabled until the base URL,
 * sender name and API key are entered in the admin. The body is {sender, to, text, encoding};
 * the key goes as a Bearer token and as X-API-Key. A real gateway with a different shape gets its
 * own subclass of this idea (one request builder), nothing else changes.
 */
@Component
@Slf4j
public class HttpSmsProvider implements SmsProvider {

    private final MessagingSettings settings;
    private final ObjectMapper mapper = new ObjectMapper();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    public HttpSmsProvider(MessagingSettings settings) {
        this.settings = settings;
    }

    @Override public String id() { return "http"; }

    @Override
    public boolean configured() {
        return validUrl(settings.get("sms.http_base_url")) && !settings.get("sms.http_sender").isBlank()
                && !settings.get("sms.http_api_key").isBlank();
    }

    /** https only, and never a loopback or private address: the admin types this, a typo must not reach inward. */
    static boolean validUrl(String url) {
        if (url == null || !url.startsWith("https://")) return false;
        try {
            String host = URI.create(url).getHost();
            if (host == null) return false;
            String h = host.toLowerCase();
            return !(h.equals("localhost") || h.endsWith(".local") || h.endsWith(".internal") || h.startsWith("127.")
                    || h.startsWith("10.") || h.startsWith("192.168.") || h.startsWith("169.254.") || h.equals("0.0.0.0")
                    || h.matches("^172\\.(1[6-9]|2[0-9]|3[01])\\..*") || h.equals("[::1]"));
        } catch (Exception e) {
            return false;
        }
    }

    @Override
    public Delivery send(String toDigits, String text, MessageText.Analysis analysis) {
        if (!configured()) return Delivery.failed("SMS gateway is not configured");
        try {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("sender", settings.get("sms.http_sender"));
            body.put("to", toDigits);
            body.put("text", text);
            body.put("encoding", "UCS2".equals(analysis.encoding()) ? "unicode" : "gsm");
            HttpRequest req = HttpRequest.newBuilder(URI.create(settings.get("sms.http_base_url")))
                    .timeout(Duration.ofSeconds(10))
                    .header("Content-Type", "application/json; charset=UTF-8")
                    .header("Authorization", "Bearer " + settings.get("sms.http_api_key"))
                    .header("X-API-Key", settings.get("sms.http_api_key"))
                    .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body)))
                    .build();
            HttpResponse<Void> res = http.send(req, HttpResponse.BodyHandlers.discarding());
            if (res.statusCode() / 100 == 2) return Delivery.sent();
            return Delivery.failed("Gateway answered " + res.statusCode());
        } catch (Exception e) {
            log.warn("SMS gateway call failed: {}", e.toString());
            return Delivery.failed("Gateway unreachable");
        }
    }
}
