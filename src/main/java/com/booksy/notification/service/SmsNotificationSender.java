package com.booksy.notification.service;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

/**
 * #287: the SMS channel, mirroring {@link PushNotificationSender}'s honest pattern —
 * {@code notification.sms.enabled} defaults to {@code false} so a fresh/dev
 * environment with no Twilio credentials logs "would send" instead of failing.
 *
 * Uses Twilio's plain REST API directly (HTTP Basic auth + form POST) rather than
 * pulling in the Twilio Java SDK as a new dependency — sufficient for sending a
 * single message per notification.
 */
@Service
@Slf4j
public class SmsNotificationSender {

    private static final String TWILIO_MESSAGES_URL_TEMPLATE =
            "https://api.twilio.com/2010-04-01/Accounts/%s/Messages.json";

    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    @Value("${notification.sms.enabled:false}")
    private boolean smsEnabled;

    @Value("${notification.sms.twilio-account-sid:}")
    private String accountSid;

    @Value("${notification.sms.twilio-auth-token:}")
    private String authToken;

    @Value("${notification.sms.twilio-from-number:}")
    private String fromNumber;

    /** SMS is switched on and has everything it needs to reach Twilio. */
    public boolean isConfigured() {
        return smsEnabled && !accountSid.isBlank() && !authToken.isBlank() && !fromNumber.isBlank();
    }

    /** Fire-and-forget: an SMS failure must never affect the email/push channels. */
    @Async
    public void send(String toPhone, String body) {
        if (!smsEnabled) {
            log.info("SMS disabled. Would send to {}", mask(toPhone));
            return;
        }
        if (accountSid.isBlank() || authToken.isBlank() || fromNumber.isBlank()) {
            log.warn("SMS enabled but Twilio credentials are not fully configured — skipping send to {}",
                    mask(toPhone));
            return;
        }
        try {
            String form = "To=" + urlEncode(toPhone) + "&From=" + urlEncode(fromNumber) + "&Body=" + urlEncode(body);
            String basicAuth = Base64.getEncoder()
                    .encodeToString((accountSid + ":" + authToken).getBytes(StandardCharsets.UTF_8));
            HttpRequest request = HttpRequest.newBuilder(URI.create(TWILIO_MESSAGES_URL_TEMPLATE.formatted(accountSid)))
                    .header("Authorization", "Basic " + basicAuth)
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(HttpRequest.BodyPublishers.ofString(form))
                    .timeout(Duration.ofSeconds(10))
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() / 100 == 2) {
                log.info("Sent SMS to {}", mask(toPhone));
            } else {
                log.warn("SMS send to {} failed with status {}: {}", mask(toPhone), response.statusCode(), response.body());
            }
        } catch (Exception ex) {
            log.error("SMS send to {} failed: {}", mask(toPhone), ex.getMessage());
        }
    }

    private static String urlEncode(String s) {
        return URLEncoder.encode(s == null ? "" : s, StandardCharsets.UTF_8);
    }

    /** Never log a raw phone number — PII. */
    private static String mask(String phone) {
        if (phone == null || phone.length() < 4) return "***";
        return "***" + phone.substring(phone.length() - 4);
    }
}
