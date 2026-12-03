package com.booksy.notification.controller;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.notification.service.NotificationChannelPolicy;
import com.booksy.notification.service.NotificationChannelPolicy.Channel;

/**
 * Per-salon channel override, platform admin only (FULL level, see AdminAccess). Salons cannot change
 * their channels; SMS and WhatsApp cannot be enabled here until the platform switches
 * (notify.sms_enabled / notify.whatsapp_enabled in platform_settings) exist and are on.
 */
@com.booksy.platform.ids.api.IdsOut(com.booksy.platform.ids.api.PublicIdKind.BUSINESS)
@RestController
@RequestMapping("/api/admin/businesses/{id}/notification-channels")
@PreAuthorize("hasRole('ADMIN')")
@RequiredArgsConstructor
public class NotificationChannelAdminController {

    private final JdbcTemplate jdbc;
    private final NotificationChannelPolicy policy;

    @GetMapping
    public Map<String, Object> get(@PathVariable @com.booksy.platform.ids.api.IdOf(com.booksy.platform.ids.api.PublicIdKind.BUSINESS) long id) {
        requireBusiness(id);
        return view(id);
    }

    @PutMapping
    public Map<String, Object> put(@PathVariable @com.booksy.platform.ids.api.IdOf(com.booksy.platform.ids.api.PublicIdKind.BUSINESS) long id, @RequestBody Map<String, Object> body, Authentication auth) {
        requireBusiness(id);
        for (String k : List.of("sms", "whatsapp")) {
            if (Boolean.TRUE.equals(body.get(k))) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "SMS/WhatsApp hələ aktiv deyil");
            }
        }
        boolean[] cur = policy.override(id);
        boolean push = flag(body, "push", cur == null || cur[0]);
        boolean email = flag(body, "email", cur == null || cur[1]);
        if (!push && !email) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Ən azı bir kanal (push və ya email) açıq qalmalıdır");
        }
        jdbc.update("INSERT INTO business_notification_channel_overrides (business_id, push_enabled, email_enabled, updated_by, updated_at) "
                + "VALUES (?,?,?,?,now()) ON CONFLICT (business_id) DO UPDATE SET push_enabled = EXCLUDED.push_enabled, "
                + "email_enabled = EXCLUDED.email_enabled, updated_by = EXCLUDED.updated_by, updated_at = now()",
                id, push, email, auth == null ? null : auth.getName());
        return view(id);
    }

    private static boolean flag(Map<String, Object> body, String key, boolean fallback) {
        Object v = body.get(key);
        if (v == null) return fallback;
        if (v instanceof Boolean b) return b;
        throw new ResponseStatusException(HttpStatus.BAD_REQUEST, key + ": true or false");
    }

    private void requireBusiness(long id) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM businesses WHERE id = ?", Integer.class, id);
        if (n == null || n == 0) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Business not found");
    }

    private Map<String, Object> view(long id) {
        boolean[] o = policy.override(id);
        List<String> effective = new ArrayList<>();
        for (Channel c : policy.allowedChannels(id)) effective.add(c.name());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("businessId", id);
        out.put("push", o == null || o[0]);
        out.put("email", o == null || o[1]);
        out.put("sms", false);
        out.put("whatsapp", false);
        out.put("overridden", o != null);
        out.put("effectiveChannels", effective);
        out.put("platformSmsEnabled", policy.platformAllows(Channel.SMS));
        out.put("platformWhatsappEnabled", policy.platformAllows(Channel.WHATSAPP));
        return out;
    }
}
