package com.booksy.notification.service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import com.booksy.notification.api.SalonPushApi;

/**
 * Salon/team push: an inbox row and an Expo push per person, honouring their preferences
 * (per-type switches per channel, quiet hours, followed specialists, own stock level).
 * Native tokens go straight to FCM v1 (Android) and APNs (iOS) through {@link NativePushSender}; Expo
 * tokens (customer app) keep using Expo's service. Tokens the provider says are dead are switched off.
 * Every failure is logged and swallowed.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class SalonPushService implements SalonPushApi {

    static final String CHAT_MESSAGE = "NEW_MESSAGE";

    private static final URI EXPO = URI.create("https://exp.host/--/api/v2/push/send");

    private final JdbcTemplate jdbc;
    private final NativePushSender nativePush;
    private final ObjectMapper json = new ObjectMapper();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    // Admin's per-salon channel override; absent in unit tests (push stays open).
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private NotificationChannelPolicy policy;

    @Value("${notification.push.expo.enabled:true}")
    private boolean expoEnabled;

    /** Optional "enhanced push security" token of the Expo project; blank = not used. */
    @Value("${notification.push.expo.access-token:}")
    private String expoAccessToken;

    /** One person's preferences (defaults: everything on, no quiet hours). */
    public record Prefs(Set<String> push, Set<String> inbox, Set<String> email, LocalTime quietStart, LocalTime quietEnd,
                        Set<String> staff, Integer stockThreshold) {
        static Prefs defaults() { return new Prefs(Set.of(), Set.of(), Set.of(), null, null, Set.of(), null); }

        public boolean pushOn(String type) { return !push.contains(type); }
        public boolean inboxOn(String type) { return !inbox.contains(type); }
        public boolean emailOn(String type) { return !email.contains(type); }
        public boolean follows(Long staffId) { return staff.isEmpty() || staffId == null || staff.contains(String.valueOf(staffId)); }

        /** Quiet hours may wrap midnight (22:00 - 07:00). */
        public boolean quiet(LocalTime now) {
            if (quietStart == null || quietEnd == null || quietStart.equals(quietEnd)) return false;
            return quietStart.isBefore(quietEnd)
                    ? !now.isBefore(quietStart) && now.isBefore(quietEnd)
                    : !now.isBefore(quietStart) || now.isBefore(quietEnd);
        }
    }

    static Set<String> csv(String s) {
        Set<String> out = new LinkedHashSet<>();
        if (s != null) for (String p : s.split(",")) if (!p.isBlank()) out.add(p.trim());
        return out;
    }

    public Prefs prefs(String email) {
        try {
            List<Prefs> r = jdbc.query("SELECT * FROM notification_preferences WHERE owner_email = ?", (rs, i) -> new Prefs(
                    csv(rs.getString("push_disabled")), csv(rs.getString("inbox_disabled")), csv(rs.getString("email_disabled")),
                    rs.getTime("quiet_start") == null ? null : rs.getTime("quiet_start").toLocalTime(),
                    rs.getTime("quiet_end") == null ? null : rs.getTime("quiet_end").toLocalTime(),
                    csv(rs.getString("staff_filter")), (Integer) rs.getObject("stock_threshold")), email.toLowerCase(Locale.ROOT));
            return r.isEmpty() ? Prefs.defaults() : r.get(0);
        } catch (Exception e) {
            log.warn("Notification preferences of {} unreadable, using defaults: {}", com.booksy.platform.LogMask.email(email), e.toString());
            return Prefs.defaults();
        }
    }

    /** Whether the owner/staff e-mail of this event type is switched on (used by the e-mail path). */
    public boolean emailAllowed(String email, String type) {
        return email == null || prefs(email).emailOn(type);
    }

    /** Owner of the salon plus, when given, the specialist's own account e-mail. */
    List<String> recipients(long businessId, Long staffId) {
        Set<String> to = new LinkedHashSet<>();
        try {
            for (String e : jdbc.queryForList("SELECT u.email FROM businesses b JOIN users u ON u.id = b.owner_id WHERE b.id = ?", String.class, businessId))
                if (e != null && !e.isBlank()) to.add(e.trim().toLowerCase(Locale.ROOT));
            if (staffId != null)
                for (String e : jdbc.queryForList("SELECT email FROM staff WHERE id = ? AND business_id = ?", String.class, staffId, businessId))
                    if (e != null && !e.isBlank()) to.add(e.trim().toLowerCase(Locale.ROOT));
        } catch (Exception e) {
            log.warn("Push recipients of business {} unreadable: {}", businessId, e.toString());
        }
        return new ArrayList<>(to);
    }

    private ZoneId zone(long businessId) {
        try {
            List<String> tz = jdbc.queryForList("SELECT timezone FROM businesses WHERE id = ?", String.class, businessId);
            if (!tz.isEmpty() && tz.get(0) != null && !tz.get(0).isBlank()) return ZoneId.of(tz.get(0));
        } catch (RuntimeException e) { /* fall through */ }
        return ZoneId.of("UTC");
    }

    @Override
    @Async
    public void notifyTeam(long businessId, Long staffId, String type, String title, String body, Map<String, String> data) {
        notifyTeamNow(businessId, staffId, type, title, body, data);
    }

    /**
     * Same as {@link #notifyTeam}, on the caller's thread. Returns the (lower-case) e-mails whose phone took
     * the push, so an e-mail for the same event can be skipped for them and kept for everyone else.
     */
    public Set<String> notifyTeamNow(long businessId, Long staffId, String type, String title, String body, Map<String, String> data) {
        Set<String> delivered = new LinkedHashSet<>();
        try {
            LocalTime now = LocalTime.now(zone(businessId));
            for (String email : recipients(businessId, staffId)) {
                if (deliver(email, businessId, staffId, type, title, body, data, now, true)) delivered.add(email);
            }
        } catch (Exception e) {
            log.warn("Team notification {} for business {} failed: {}", type, businessId, e.toString());
        }
        return delivered;
    }

    private boolean pushOpen(long businessId) {
        return policy == null || policy.pushAllowed(businessId);
    }

    @Override
    @Async
    public void newChatMessage(long businessId, String customerName, String text, String conversationId) {
        try {
            LocalTime now = LocalTime.now(zone(businessId));
            String first = customerName == null ? "" : customerName.strip().split("\\s+")[0];
            String title = first.isBlank() ? "Yeni mesaj" : first;
            String body = CustomerPush.preview(text, "Yeni mesaj");
            Map<String, String> data = Map.of("type", CHAT_MESSAGE, "route", "/section/messages",
                    "conversationId", conversationId == null ? "" : conversationId, "businessId", String.valueOf(businessId));
            for (String email : recipients(businessId, null)) {
                Prefs p = prefs(email);
                if (!p.pushOn(CHAT_MESSAGE) || p.quiet(now) || !pushOpen(businessId)) continue;
                pushTo(email, CHAT_MESSAGE, title, body, data);   // the conversation list is the inbox: no inbox row
            }
        } catch (Exception e) {
            log.warn("Chat push for business {} failed: {}", businessId, e.toString());
        }
    }

    @Override
    @Async
    public void stockMoved(long businessId, long productId, String productName, int before, int after, int productThreshold) {
        try {
            LocalTime now = LocalTime.now(zone(businessId));
            for (String email : recipients(businessId, null)) {
                Prefs p = prefs(email);
                int level = p.stockThreshold() != null ? p.stockThreshold() : productThreshold;
                if (!(before > level && after <= level)) continue; // only the moment the level is crossed
                String body = after == 0 ? productName + ": 0" : productName + ": " + after;
                deliver(email, businessId, null, STOCK_LOW, "STOCK", body, Map.of("route", "/section/inventory", "productId", String.valueOf(productId)), now, false);
            }
        } catch (Exception e) {
            log.warn("Stock alert for product {} failed: {}", productId, e.toString());
        }
    }

    private boolean deliver(String email, long businessId, Long staffId, String type, String title, String body,
                            Map<String, String> data, LocalTime now, boolean checkStaff) {
        Prefs p = prefs(email);
        if (checkStaff && staffId != null && !p.follows(staffId)) return false;
        if (p.inboxOn(type)) {
            try {
                jdbc.update("INSERT INTO inbox_notifications (owner_email, business_id, type, title, body, data) VALUES (?,?,?,?,?,?)",
                        email, businessId, type, title, body, data == null ? null : json.writeValueAsString(data));
            } catch (Exception e) {
                log.warn("Inbox row for {} failed: {}", com.booksy.platform.LogMask.email(email), e.toString());
            }
        }
        if (!p.pushOn(type) || p.quiet(now) || !pushOpen(businessId)) return false;
        return pushTo(email, type, title, body, data);
    }

    /** True when at least one phone accepted the push. */
    private boolean pushTo(String email, String type, String title, String body, Map<String, String> data) {
        List<Map<String, Object>> rows;
        try {
            rows = jdbc.queryForList("SELECT token, platform FROM device_tokens WHERE owner_email = ? AND active AND (app IS NULL OR app <> 'CUSTOMER')", email);
        } catch (Exception e) {
            log.warn("Device tokens of {} unreadable: {}", com.booksy.platform.LogMask.email(email), e.toString());
            return false;
        }
        boolean delivered = false;
        List<String> expo = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            String t = String.valueOf(row.get("token"));
            String platform = String.valueOf(row.get("platform")).toUpperCase(Locale.ROOT);
            if (t.startsWith("ExponentPushToken[") || t.startsWith("ExpoPushToken[")) { expo.add(t); continue; }
            NativePushSender.Outcome o = switch (platform) {
                case "ANDROID" -> nativePush.sendAndroid(t, title, body, channelOf(type), data);
                case "IOS" -> nativePush.sendIos(t, title, body, data);
                default -> NativePushSender.Outcome.NOT_CONFIGURED;   // browsers have their own path
            };
            if (o == NativePushSender.Outcome.UNREGISTERED) jdbc.update("UPDATE device_tokens SET active = FALSE WHERE token = ?", t);
            if (o == NativePushSender.Outcome.SENT) delivered = true;
        }
        if (!expo.isEmpty() && expoPush(expo, type, title, body, data)) delivered = true;
        return delivered;
    }

    /** Expo-issued tokens (the customer app) still go through Expo's service. */
    private boolean expoPush(List<String> tokens, String type, String title, String body, Map<String, String> data) {
        if (!expoEnabled) return false;
        boolean any = false;
        try {
            List<Map<String, Object>> msgs = new ArrayList<>();
            for (String t : tokens) {
                Map<String, Object> m = new java.util.LinkedHashMap<>();
                m.put("to", t);
                m.put("title", title);
                m.put("body", body == null ? "" : body);
                m.put("sound", "default");
                m.put("channelId", channelOf(type));
                m.put("data", data == null ? Map.of() : data);
                msgs.add(m);
            }
            HttpRequest.Builder rb = HttpRequest.newBuilder(EXPO).header("Content-Type", "application/json").header("Accept", "application/json")
                    .timeout(Duration.ofSeconds(10));
            if (expoAccessToken != null && !expoAccessToken.isBlank()) rb.header("Authorization", "Bearer " + expoAccessToken);
            HttpResponse<String> r = http.send(rb.POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(msgs))).build(), HttpResponse.BodyHandlers.ofString());
            if (r.statusCode() / 100 != 2) { log.warn("Expo push answered {}: {}", r.statusCode(), r.body()); return false; }
            JsonNode res = json.readTree(r.body()).path("data");
            for (int i = 0; i < res.size() && i < tokens.size(); i++) {
                JsonNode t = res.get(i);
                if ("error".equals(t.path("status").asText())) {
                    if ("DeviceNotRegistered".equals(t.path("details").path("error").asText())) {
                        jdbc.update("UPDATE device_tokens SET active = FALSE WHERE token = ?", tokens.get(i));
                    }
                } else {
                    any = true;
                }
            }
        } catch (Exception e) {
            log.warn("Expo push failed: {}", e.toString());
        }
        return any;
    }

    /** Android channel ids the app creates: bookings, stock, reviews, messages (everything else rides on bookings). */
    static String channelOf(String type) {
        return switch (type) {
            case STOCK_LOW -> "stock";
            case REVIEW_NEW -> "reviews";
            case CHAT_MESSAGE -> "messages";
            default -> "bookings";
        };
    }
}
