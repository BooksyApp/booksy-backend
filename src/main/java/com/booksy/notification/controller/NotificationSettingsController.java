package com.booksy.notification.controller;

import java.util.Map;

import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.booksy.notification.service.NotificationSettingsService;

/** salon-hub Setup > Notifications. Tenant-scoped by the /api filter. */
@com.booksy.platform.ids.api.IdsOut(com.booksy.platform.ids.api.PublicIdKind.BUSINESS) // settings row is per business
@RestController
@RequestMapping("/api/businesses/{businessId}/notification-settings")
@RequiredArgsConstructor
public class NotificationSettingsController {

    private final NotificationSettingsService settings;

    @GetMapping
    public Map<String, Object> get(@PathVariable long businessId) {
        return withoutInternalId(settings.get(businessId));
    }

    @PutMapping
    public Map<String, Object> save(@PathVariable long businessId, @RequestBody Map<String, Object> body) {
        return withoutInternalId(settings.save(businessId, body));
    }

    /**
     * UUID phase 2: the row's own id belongs to business_notification_settings, an internal table
     * with no public id — drop it rather than let it be read as a business id. business_id
     * leaves as the salon's public UUID (@IdsOut well-known keys).
     */
    private static Map<String, Object> withoutInternalId(Map<String, Object> row) {
        if (row == null) return null;
        Map<String, Object> out = new java.util.LinkedHashMap<>(row);
        out.remove("id");
        return out;
    }
}
