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
@RestController
@RequestMapping("/api/businesses/{businessId}/notification-settings")
@RequiredArgsConstructor
public class NotificationSettingsController {

    private final NotificationSettingsService settings;

    @GetMapping
    public Map<String, Object> get(@PathVariable long businessId) {
        return settings.get(businessId);
    }

    @PutMapping
    public Map<String, Object> save(@PathVariable long businessId, @RequestBody Map<String, Object> body) {
        return settings.save(businessId, body);
    }
}
