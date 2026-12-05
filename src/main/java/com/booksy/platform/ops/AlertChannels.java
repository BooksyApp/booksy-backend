package com.booksy.platform.ops;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import com.booksy.notification.api.PlatformMessageApi;

/**
 * Where alerts go: e-mail (existing mail pipeline) and Telegram (bot API). Settings live in platform_settings:
 * app.alert_email, app.alert_telegram_token (write-only), app.alert_telegram_chat_id, app.alert_kind.&lt;KIND&gt;.
 * A channel that is not configured answers SKIPPED; nothing here ever throws or logs the bot token.
 */
@Component
@Slf4j
public class AlertChannels {

    public static final String SENT = "SENT";
    public static final String SKIPPED = "SKIPPED";
    public static final String FAILED = "FAILED";

    static final String EMAIL_KEY = "app.alert_email";
    static final String TOKEN_KEY = "app.alert_telegram_token";
    static final String CHAT_KEY = "app.alert_telegram_chat_id";
    static final String KIND_PREFIX = "app.alert_kind.";
    static final String ADMIN_BASE = "https://admin.getbooqi.tech/super-cloundo";

    private final JdbcTemplate jdbc;
    private final PlatformMessageApi messages;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    public AlertChannels(JdbcTemplate jdbc, PlatformMessageApi messages) {
        this.jdbc = jdbc;
        this.messages = messages;
    }

    public String setting(String key) {
        try {
            List<String> v = jdbc.queryForList("SELECT value FROM platform_settings WHERE key = ?", String.class, key);
            return v.isEmpty() || v.get(0) == null ? "" : v.get(0).trim();
        } catch (RuntimeException e) {
            return "";
        }
    }

    public void save(String key, String value, String by) {
        jdbc.update("INSERT INTO platform_settings (key, value, updated_at, updated_by) VALUES (?, ?, now(), ?) "
                + "ON CONFLICT (key) DO UPDATE SET value = EXCLUDED.value, updated_at = now(), updated_by = EXCLUDED.updated_by",
                key, value, by);
    }

    public boolean kindEnabled(String kind) {
        return !"false".equalsIgnoreCase(setting(KIND_PREFIX + kind));
    }

    public boolean telegramConfigured() {
        return !setting(TOKEN_KEY).isEmpty() && !setting(CHAT_KEY).isEmpty();
    }

    /** Same short message everywhere: title, one line, admin link. */
    public static String text(String title, String detail, String linkPath) {
        StringBuilder b = new StringBuilder("booqi: ").append(title);
        if (detail != null && !detail.isBlank()) b.append('\n').append(detail);
        if (linkPath != null && !linkPath.isBlank()) b.append('\n').append(ADMIN_BASE).append(linkPath);
        return b.toString();
    }

    /** @return {email, telegram} results, each SENT / SKIPPED / FAILED. */
    public Map<String, String> send(String title, String detail, String linkPath) {
        String text = text(title, detail, linkPath);
        return Map.of("email", sendEmail(title, text), "telegram", sendTelegram(text));
    }

    String sendEmail(String title, String text) {
        try {
            String to = setting(EMAIL_KEY);
            if (to.isEmpty()) return SKIPPED;
            String subject = "booqi: " + title;
            return messages.sendOpsAlert(to, subject.length() > 200 ? subject.substring(0, 200) : subject, text) ? SENT : FAILED;
        } catch (RuntimeException e) {
            log.warn("Alert e-mail failed: {}", e.getClass().getSimpleName());
            return FAILED;
        }
    }

    String sendTelegram(String text) {
        try {
            String token = setting(TOKEN_KEY);
            String chat = setting(CHAT_KEY);
            if (token.isEmpty() || chat.isEmpty()) return SKIPPED;
            String form = "chat_id=" + URLEncoder.encode(chat, StandardCharsets.UTF_8)
                    + "&text=" + URLEncoder.encode(text, StandardCharsets.UTF_8) + "&disable_web_page_preview=true";
            HttpRequest req = HttpRequest.newBuilder(URI.create("https://api.telegram.org/bot" + token + "/sendMessage"))
                    .timeout(Duration.ofSeconds(10))
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(HttpRequest.BodyPublishers.ofString(form)).build();
            HttpResponse<Void> res = http.send(req, HttpResponse.BodyHandlers.discarding());
            if (res.statusCode() / 100 == 2) return SENT;
            log.warn("Alert Telegram answered HTTP {}", res.statusCode());
            return FAILED;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return FAILED;
        } catch (Exception e) {
            // never log the exception message: it can carry the request URL, which contains the bot token
            log.warn("Alert Telegram failed: {}", e.getClass().getSimpleName());
            return FAILED;
        }
    }

    public static String kindKey(String kind) {
        return KIND_PREFIX + kind.toUpperCase(Locale.ROOT);
    }
}
