package com.booksy.notification.service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

/**
 * #305: the push channel, mirroring {@link NotificationSender}'s honest email pattern —
 * {@code notification.push.enabled} defaults to {@code false} so a fresh/dev environment
 * with no FCM server key just logs "would send" instead of silently failing every call.
 *
 * Uses FCM's legacy HTTP API (a single server-key header, no OAuth/service-account
 * setup) rather than pulling in the Firebase Admin SDK as a new dependency — sufficient
 * for a single server key per business needs; migrate to HTTP v1 if per-app credentials
 * are ever required.
 */
@Service
@Slf4j
public class PushNotificationSender {

    private static final URI FCM_LEGACY_ENDPOINT = URI.create("https://fcm.googleapis.com/fcm/send");

    /**
     * The customer app is an Expo build, so its tokens look like
     * {@code ExponentPushToken[xxx]} and are not FCM tokens: posting one to FCM is a
     * guaranteed failure. Expo's own service takes them with no server key, which is why
     * this path does not require one.
     */
    private static final URI EXPO_ENDPOINT = URI.create("https://exp.host/--/api/v2/push/send");

    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    @Value("${notification.push.enabled:false}")
    private boolean pushEnabled;

    @Value("${notification.push.fcm-server-key:}")
    private String fcmServerKey;

    /** Browser (web push) subscriptions: independent of the FCM/Expo switch; VAPID keys self-generate. */
    @org.springframework.beans.factory.annotation.Autowired
    private WebPushService webPush;

    @org.springframework.beans.factory.annotation.Autowired
    private com.booksy.notification.repository.DeviceTokenRepository deviceTokens;

    /** Fire-and-forget: a push failure must never affect the email channel or the caller. */
    @Async
    public void send(String deviceToken, String title, String body) {
        if (WebPushService.isSubscription(deviceToken)) {
            int status = webPush.send(deviceToken, title, body);
            if (status == 404 || status == 410) {
                // The browser dropped this subscription: stop sending to it.
                for (var d : deviceTokens.findByToken(deviceToken)) {
                    d.setActive(false);
                    deviceTokens.save(d);
                }
            }
            return;
        }
        if (!pushEnabled) {
            log.info("Push disabled. Would send '{}' to device token {}", title, mask(deviceToken));
            return;
        }
        boolean expo = deviceToken != null
                && (deviceToken.startsWith("ExponentPushToken[") || deviceToken.startsWith("ExpoPushToken["));
        if (!expo && (fcmServerKey == null || fcmServerKey.isBlank())) {
            log.warn("Push enabled but notification.push.fcm-server-key is not set — skipping send to {}",
                    mask(deviceToken));
            return;
        }
        try {
            String payload = expo
                    ? """
                    {"to":"%s","title":"%s","body":"%s","sound":"default"}
                    """.formatted(deviceToken, escape(title), escape(body))
                    : """
                    {"to":"%s","notification":{"title":"%s","body":"%s"}}
                    """.formatted(deviceToken, escape(title), escape(body));
            HttpRequest.Builder builder = HttpRequest.newBuilder(expo ? EXPO_ENDPOINT : FCM_LEGACY_ENDPOINT)
                    .header("Content-Type", "application/json");
            if (!expo) builder.header("Authorization", "key=" + fcmServerKey);
            HttpRequest request = builder
                    .POST(HttpRequest.BodyPublishers.ofString(payload))
                    .timeout(Duration.ofSeconds(10))
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() / 100 == 2) {
                log.info("Sent push '{}' to {}", title, mask(deviceToken));
            } else {
                log.warn("Push send to {} failed with status {}: {}", mask(deviceToken), response.statusCode(), response.body());
            }
        } catch (Exception ex) {
            log.error("Push send to {} failed: {}", mask(deviceToken), ex.getMessage());
        }
    }

    private static String escape(String s) {
        return s == null ? "" : s.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    /** Never log a raw device token — PII/credential-shaped. */
    private static String mask(String token) {
        if (token == null || token.length() < 8) return "***";
        return token.substring(0, 4) + "…" + token.substring(token.length() - 4);
    }
}
