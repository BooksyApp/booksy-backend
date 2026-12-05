package com.booksy.platform.ops;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** Alerts list, alert channel settings and a test button (FULL admins only, see AdminAccess). */
@RestController
@RequestMapping("/api/admin")
@PreAuthorize("hasRole('ADMIN')")
public class AlertAdminController {

    private static final java.util.regex.Pattern EMAIL = java.util.regex.Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");
    private static final java.util.regex.Pattern TOKEN = java.util.regex.Pattern.compile("^\\d{5,15}:[A-Za-z0-9_-]{20,80}$");
    private static final java.util.regex.Pattern CHAT = java.util.regex.Pattern.compile("^(-?\\d{1,20}|@[A-Za-z0-9_]{3,64})$");

    private final AlertService alerts;
    private final AlertChannels channels;
    private final JdbcTemplate jdbc;

    public AlertAdminController(AlertService alerts, AlertChannels channels, JdbcTemplate jdbc) {
        this.alerts = alerts;
        this.channels = channels;
        this.jdbc = jdbc;
    }

    @GetMapping("/alerts")
    public List<Map<String, Object>> list(@RequestParam(defaultValue = "50") int limit) {
        return alerts.recent(limit);
    }

    @GetMapping("/alert-settings")
    public Map<String, Object> settings() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("emailTo", channels.setting(AlertChannels.EMAIL_KEY));
        out.put("telegramConfigured", channels.telegramConfigured());
        out.put("telegramChatId", channels.setting(AlertChannels.CHAT_KEY));
        Map<String, Boolean> enabled = new LinkedHashMap<>();
        for (String k : AlertService.KINDS) enabled.put(k, channels.kindEnabled(k));
        out.put("enabled", enabled);
        return out;
    }

    @PutMapping("/alert-settings")
    public Map<String, Object> update(Authentication auth, @RequestBody Map<String, Object> body) {
        String by = auth == null || auth.getName() == null ? "unknown" : auth.getName();
        List<String> changed = new java.util.ArrayList<>();
        if (body.containsKey("emailTo") && body.get("emailTo") != null) {
            String v = body.get("emailTo").toString().trim();
            if (!v.isEmpty() && !EMAIL.matcher(v).matches()) bad("E-poçt ünvanı düzgün deyil");
            channels.save(AlertChannels.EMAIL_KEY, v, by);
            changed.add("email");
        }
        if (body.containsKey("telegramChatId") && body.get("telegramChatId") != null) {
            String v = body.get("telegramChatId").toString().trim();
            if (!v.isEmpty() && !CHAT.matcher(v).matches()) bad("Telegram chat id düzgün deyil");
            channels.save(AlertChannels.CHAT_KEY, v, by);
            changed.add("telegram_chat");
        }
        Object tok = body.get("telegramBotToken");
        if (tok != null && !tok.toString().isBlank()) {
            String v = tok.toString().trim();
            if (!TOKEN.matcher(v).matches()) bad("Telegram bot token formatı düzgün deyil");
            channels.save(AlertChannels.TOKEN_KEY, v, by);
            changed.add("telegram_token");
        }
        if (body.get("enabled") instanceof Map<?, ?> en) {
            for (Map.Entry<?, ?> e : en.entrySet()) {
                String k = String.valueOf(e.getKey());
                if (!AlertService.KINDS.contains(k)) bad("Naməlum alert növü: " + k);
                if (!(e.getValue() instanceof Boolean on)) bad("enabled." + k + ": true və ya false");
                else {
                    channels.save(AlertChannels.kindKey(k), on ? "true" : "false", by);
                    changed.add(k + "=" + on);
                }
            }
        }
        // names of what changed only: never the token, never the address
        audit(by, "alert_settings.update", String.join(",", changed));
        return settings();
    }

    @PostMapping("/alerts/test")
    public Map<String, String> test(Authentication auth) {
        String by = auth == null || auth.getName() == null ? "unknown" : auth.getName();
        Map<String, String> r = channels.send("Test xəbərdarlığı", "Bu, booqi xəbərdarlıq kanallarının yoxlamasıdır", "/alerts");
        audit(by, "alert_settings.test", "email=" + r.get("email") + ",telegram=" + r.get("telegram"));
        return r;
    }

    private void audit(String actor, String action, String detail) {
        try {
            jdbc.update("INSERT INTO admin_audit (actor_email, action, target_type, target_id, detail) VALUES (?, ?, 'alerts', NULL, ?)",
                    actor, action, detail.length() > 480 ? detail.substring(0, 480) : detail);
        } catch (RuntimeException e) {
            // an audit failure must not undo the change
        }
    }

    private static void bad(String msg) {
        throw new ResponseStatusException(HttpStatus.BAD_REQUEST, msg);
    }
}
