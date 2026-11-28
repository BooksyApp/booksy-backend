package com.booksy.notification.service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.Map;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.jsonwebtoken.Jwts;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Sends to the phone's own push service, with no Expo credentials involved:
 * Android registration tokens through Firebase Cloud Messaging HTTP v1 (service account), iOS
 * device tokens straight to APNs (token-based .p8 key over HTTP/2). Each side is optional:
 * when its credentials are not configured (or unreadable) it logs once and skips, and never
 * stops the application from starting.
 */
@Component
@Slf4j
public class NativePushSender {

    public enum Outcome { SENT, UNREGISTERED, FAILED, NOT_CONFIGURED }

    private final ObjectMapper json = new ObjectMapper();
    private final HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_2).connectTimeout(Duration.ofSeconds(5)).build();

    /** Firebase service account: the JSON text itself, or a file path in {@code ...-file}. */
    @Value("${notification.push.fcm.service-account-json:}")
    private String fcmJson = "";
    @Value("${notification.push.fcm.service-account-file:}")
    private String fcmFile = "";

    @Value("${notification.push.apns.key-id:}")
    private String apnsKeyId = "";
    @Value("${notification.push.apns.team-id:}")
    private String apnsTeamId = "";
    /** Contents of the AuthKey_XXXX.p8 file (PEM, newlines may be written as \n). */
    @Value("${notification.push.apns.private-key:}")
    private String apnsKey = "";
    @Value("${notification.push.apns.bundle-id:az.booqi.business}")
    private String apnsTopic = "az.booqi.business";
    /** Topic for tokens registered by the customer app (az.booqi.app). */
    @Value("${notification.push.apns.customer-bundle-id:az.booqi.app}")
    private String apnsCustomerTopic = "az.booqi.app";
    /** false = sandbox gateway (development builds). TestFlight and store builds use production. */
    @Value("${notification.push.apns.production:true}")
    private boolean apnsProduction = true;

    private volatile String warnedFcm;
    private volatile String warnedApns;
    private volatile String fcmAccess;
    private volatile Instant fcmAccessUntil = Instant.EPOCH;
    private volatile String apnsJwt;
    private volatile Instant apnsJwtUntil = Instant.EPOCH;

    // ------------------------------------------------------------------ FCM

    private JsonNode account() {
        try {
            String raw = fcmJson != null && !fcmJson.isBlank() ? fcmJson
                    : fcmFile != null && !fcmFile.isBlank() ? Files.readString(Path.of(fcmFile)) : null;
            return raw == null ? null : json.readTree(raw);
        } catch (Exception e) {
            if (!"bad".equals(warnedFcm)) { warnedFcm = "bad"; log.warn("Firebase service account unreadable, Android push is off: {}", e.toString()); }
            return null;
        }
    }

    static PrivateKey pkcs8(String pem, String alg) throws Exception {
        String body = pem.replace("\\n", "\n").replaceAll("-----(BEGIN|END)[A-Z ]*-----", "").replaceAll("\\s", "");
        return KeyFactory.getInstance(alg).generatePrivate(new PKCS8EncodedKeySpec(Base64.getDecoder().decode(body)));
    }

    private String fcmToken(JsonNode acc) throws Exception {
        if (fcmAccess != null && Instant.now().isBefore(fcmAccessUntil)) return fcmAccess;
        String uri = acc.path("token_uri").asText("https://oauth2.googleapis.com/token");
        Instant now = Instant.now();
        String assertion = Jwts.builder().issuer(acc.path("client_email").asText()).claim("scope", "https://www.googleapis.com/auth/firebase.messaging")
                .audience().add(uri).and().issuedAt(Date.from(now)).expiration(Date.from(now.plusSeconds(3000)))
                .signWith(pkcs8(acc.path("private_key").asText(), "RSA"), Jwts.SIG.RS256).compact();
        HttpResponse<String> r = http.send(HttpRequest.newBuilder(URI.create(uri)).header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString("grant_type=urn%3Aietf%3Aparams%3Aoauth%3Agrant-type%3Ajwt-bearer&assertion=" + assertion))
                .timeout(Duration.ofSeconds(10)).build(), HttpResponse.BodyHandlers.ofString());
        if (r.statusCode() / 100 != 2) throw new IllegalStateException("token endpoint " + r.statusCode());
        fcmAccess = json.readTree(r.body()).path("access_token").asText();
        fcmAccessUntil = now.plusSeconds(2700);
        return fcmAccess;
    }

    public boolean fcmConfigured() { return account() != null; }

    public Outcome sendAndroid(String token, String title, String body, String channelId, Map<String, String> data) {
        JsonNode acc = account();
        if (acc == null) {
            if (warnedFcm == null) { warnedFcm = "off"; log.info("FCM service account not configured (notification.push.fcm.service-account-json/-file): Android push is skipped"); }
            return Outcome.NOT_CONFIGURED;
        }
        try {
            Map<String, Object> notif = new LinkedHashMap<>();
            notif.put("title", title);
            notif.put("body", body == null ? "" : body);
            Map<String, Object> android = Map.of("priority", "HIGH", "notification", Map.of("channel_id", channelId, "sound", "default"));
            Map<String, Object> msg = new LinkedHashMap<>();
            msg.put("token", token);
            msg.put("notification", notif);
            msg.put("android", android);
            msg.put("data", data == null ? Map.of() : data);   // FCM data values must be strings
            String url = "https://fcm.googleapis.com/v1/projects/" + acc.path("project_id").asText() + "/messages:send";
            HttpResponse<String> r = http.send(HttpRequest.newBuilder(URI.create(url)).header("Content-Type", "application/json")
                    .header("Authorization", "Bearer " + fcmToken(acc))
                    .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(Map.of("message", msg)))).timeout(Duration.ofSeconds(10)).build(),
                    HttpResponse.BodyHandlers.ofString());
            if (r.statusCode() / 100 == 2) return Outcome.SENT;
            String err = r.body();
            if (r.statusCode() == 404 || err.contains("UNREGISTERED") || (r.statusCode() == 400 && err.contains("INVALID_ARGUMENT") && err.contains("registration token"))) return Outcome.UNREGISTERED;
            log.warn("FCM answered {}: {}", r.statusCode(), err.length() > 300 ? err.substring(0, 300) : err);
            return Outcome.FAILED;
        } catch (Exception e) {
            log.warn("FCM send failed: {}", e.toString());
            return Outcome.FAILED;
        }
    }

    // ----------------------------------------------------------------- APNs

    public boolean apnsConfigured() {
        return !apnsKeyId.isBlank() && !apnsTeamId.isBlank() && !apnsKey.isBlank();
    }

    private String apnsToken() throws Exception {
        if (apnsJwt != null && Instant.now().isBefore(apnsJwtUntil)) return apnsJwt;
        Instant now = Instant.now();
        apnsJwt = Jwts.builder().header().keyId(apnsKeyId).and().issuer(apnsTeamId).issuedAt(Date.from(now))
                .signWith(pkcs8(apnsKey, "EC"), Jwts.SIG.ES256).compact();
        apnsJwtUntil = now.plusSeconds(2400);   // APNs wants a fresh token every 20-60 minutes
        return apnsJwt;
    }

    public Outcome sendIos(String deviceToken, String title, String body, Map<String, String> data) {
        return sendIos(deviceToken, title, body, data, null);
    }

    /** {@code app} CUSTOMER picks the customer bundle id as APNs topic; anything else the business one. */
    public Outcome sendIos(String deviceToken, String title, String body, Map<String, String> data, String app) {
        if (!apnsConfigured()) {
            if (warnedApns == null) { warnedApns = "off"; log.info("APNs key not configured (notification.push.apns.key-id/team-id/private-key): iOS push is skipped"); }
            return Outcome.NOT_CONFIGURED;
        }
        try {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("aps", Map.of("alert", Map.of("title", title, "body", body == null ? "" : body), "sound", "default"));
            if (data != null) payload.putAll(data);
            String host = apnsProduction ? "https://api.push.apple.com" : "https://api.sandbox.push.apple.com";
            HttpResponse<String> r = http.send(HttpRequest.newBuilder(URI.create(host + "/3/device/" + deviceToken))
                    .header("authorization", "bearer " + apnsToken()).header("apns-topic", "CUSTOMER".equals(app) ? apnsCustomerTopic : apnsTopic).header("apns-push-type", "alert")
                    .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(payload), StandardCharsets.UTF_8)).timeout(Duration.ofSeconds(10)).build(),
                    HttpResponse.BodyHandlers.ofString());
            if (r.statusCode() == 200) return Outcome.SENT;
            if (r.statusCode() == 410 || (r.statusCode() == 400 && r.body().contains("BadDeviceToken"))) return Outcome.UNREGISTERED;
            log.warn("APNs answered {}: {}", r.statusCode(), r.body());
            return Outcome.FAILED;
        } catch (Exception e) {
            log.warn("APNs send failed: {}", e.toString());
            return Outcome.FAILED;
        }
    }
}
