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

    @org.springframework.beans.factory.annotation.Autowired
    private NativePushSender nativePush;

    /** Fire-and-forget: a push failure must never affect the email channel or the caller. */
    @Async
    public void send(String deviceToken, String title, String body) {
        sendLegacy(deviceToken, title, body);
    }

    private static boolean isExpo(String token) {
        return token != null && (token.startsWith("ExponentPushToken[") || token.startsWith("ExpoPushToken["));
    }

    /** A phone's own FCM / APNs token (not an Expo one, not a browser subscription). */
    private static boolean isNative(com.booksy.notification.model.DeviceToken d) {
        String p = d.getPlatform() == null ? "" : d.getPlatform().toUpperCase(java.util.Locale.ROOT);
        return ("IOS".equals(p) || "ANDROID".equals(p)) && !isExpo(d.getToken()) && !WebPushService.isSubscription(d.getToken());
    }

    /** Whether a customer push to this device can go out right now (used to choose reminder channels). */
    public boolean canReach(com.booksy.notification.model.DeviceToken d) {
        if ("BUSINESS".equals(d.getApp())) return false;   // a salon device never gets a customer push
        if (WebPushService.isSubscription(d.getToken())) return true;
        if (isNative(d)) {
            if (!"CUSTOMER".equals(d.getApp())) return false;
            return "IOS".equalsIgnoreCase(d.getPlatform()) ? nativePush.apnsConfigured() : nativePush.fcmConfigured();
        }
        return pushEnabled;
    }

    /**
     * The customer fan-out: native tokens registered by the customer app go straight to FCM / APNs
     * with {@code data} (type, ids, route); browser and Expo tokens keep the old text. Tokens of the
     * business app on the same e-mail are never used here.
     */
    @Async
    public void sendToCustomer(String email, String channelId, String title, String body,
                               String legacyTitle, String legacyBody, java.util.Map<String, String> data) {
        sendToCustomerNow(email, channelId, title, body, legacyTitle, legacyBody, data);
    }

    private static boolean isMobile(com.booksy.notification.model.DeviceToken d) {
        String p = d.getPlatform() == null ? "" : d.getPlatform().toUpperCase(java.util.Locale.ROOT);
        return "IOS".equals(p) || "ANDROID".equals(p);
    }

    /**
     * Same fan-out, run on the caller's thread. True when the provider accepted the push on at least one
     * phone (browser subscriptions are still sent but do not count): the caller falls back to email when
     * this is false, e.g. every token was unregistered or push is not configured.
     */
    public boolean sendToCustomerNow(String email, String channelId, String title, String body,
                                     String legacyTitle, String legacyBody, java.util.Map<String, String> data) {
        if (email == null || email.isBlank()) return false;
        boolean delivered = false;
        for (var d : deviceTokens.findByOwnerEmailAndActiveTrue(email)) {
            try {
                // MULTI-ROLE: one e-mail can be a customer and salon staff; the Business app's devices (native, Expo or
                // browser) never receive customer pushes.
                if ("BUSINESS".equals(d.getApp())) continue;
                if (!isNative(d)) {
                    boolean ok = sendLegacy(d.getToken(), legacyTitle, legacyBody);
                    if (ok && isMobile(d)) delivered = true;
                    continue;
                }
                if (!"CUSTOMER".equals(d.getApp())) continue;
                NativePushSender.Outcome o = "IOS".equalsIgnoreCase(d.getPlatform())
                        ? nativePush.sendIos(d.getToken(), title, body, data, "CUSTOMER")
                        : nativePush.sendAndroid(d.getToken(), title, body, channelId, data);
                if (o == NativePushSender.Outcome.UNREGISTERED) deactivate(d.getToken());
                if (o == NativePushSender.Outcome.SENT) delivered = true;
            } catch (Exception ex) {
                log.warn("Customer push to {} failed: {}", mask(d.getToken()), ex.toString());
            }
        }
        return delivered;
    }

    private void deactivate(String token) {
        for (var d : deviceTokens.findByToken(token)) {
            d.setActive(false);
            deviceTokens.save(d);
        }
    }

    private boolean sendLegacy(String deviceToken, String title, String body) {
        if (WebPushService.isSubscription(deviceToken)) {
            int status = webPush.send(deviceToken, title, body);
            if (status == 404 || status == 410) {
                // The browser dropped this subscription: stop sending to it.
                for (var d : deviceTokens.findByToken(deviceToken)) {
                    d.setActive(false);
                    deviceTokens.save(d);
                }
            }
            return status / 100 == 2;
        }
        if (!pushEnabled) {
            log.info("Push disabled. Would send '{}' to device token {}", title, mask(deviceToken));
            return false;
        }
        boolean expo = deviceToken != null
                && (deviceToken.startsWith("ExponentPushToken[") || deviceToken.startsWith("ExpoPushToken["));
        if (!expo && (fcmServerKey == null || fcmServerKey.isBlank())) {
            log.warn("Push enabled but notification.push.fcm-server-key is not set — skipping send to {}",
                    mask(deviceToken));
            return false;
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
                if (expo && response.body() != null && response.body().contains("DeviceNotRegistered")) {
                    deactivate(deviceToken);   // Expo answers 200 with a per-ticket error: the token is dead
                    return false;
                }
                log.info("Sent push '{}' to {}", title, mask(deviceToken));
                return true;
            }
            log.warn("Push send to {} failed with status {}: {}", mask(deviceToken), response.statusCode(), response.body());
            return false;
        } catch (Exception ex) {
            log.error("Push send to {} failed: {}", mask(deviceToken), ex.getMessage());
            return false;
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
