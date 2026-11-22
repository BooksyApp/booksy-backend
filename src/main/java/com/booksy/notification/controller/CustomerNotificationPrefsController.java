package com.booksy.notification.controller;

import java.util.Map;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.notification.service.CustomerNotificationPrefs;

/** The caller's own notification choices; the owner is the JWT subject, never a request field. */
@RestController
@RequiredArgsConstructor
public class CustomerNotificationPrefsController {

    private final CustomerNotificationPrefs prefs;

    @GetMapping("/api/customer/notification-preferences")
    public Map<String, Map<String, Boolean>> get(Authentication auth) {
        return prefs.get(email(auth));
    }

    @PutMapping("/api/customer/notification-preferences")
    public Map<String, Map<String, Boolean>> put(Authentication auth, @RequestBody Map<String, Object> body) {
        return prefs.put(email(auth), body);
    }

    private static String email(Authentication auth) {
        if (auth == null || auth.getName() == null) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        return auth.getName();
    }
}
