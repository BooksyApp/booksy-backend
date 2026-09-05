package com.booksy.notification.controller;

import java.time.LocalDateTime;

import jakarta.validation.Valid;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import com.booksy.notification.dto.DeviceTokenRequest;
import com.booksy.notification.model.DeviceToken;
import com.booksy.notification.repository.DeviceTokenRepository;

/**
 * #305: register/unregister a client's push token. Auth-only — {@code /api/notifications/**}
 * has no public-route carve-out (see PublicRoutes/SecurityConfig), so this always runs
 * behind the JWT filter; {@code auth.getName()} is the same email identity notification_log
 * already keys deliveries by.
 */
@RestController
@RequestMapping("/api/notifications/device-tokens")
@RequiredArgsConstructor
public class DeviceTokenController {

    private final DeviceTokenRepository repository;

    @PostMapping
    public ResponseEntity<DeviceToken> register(Authentication auth, @Valid @RequestBody DeviceTokenRequest req) {
        if (auth == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        DeviceToken entry = repository.findByOwnerEmailAndToken(auth.getName(), req.token())
                .orElseGet(DeviceToken::new);
        entry.setOwnerEmail(auth.getName());
        entry.setToken(req.token());
        entry.setPlatform(req.platform());
        entry.setActive(true);
        entry.setLastSeenAt(LocalDateTime.now());
        return ResponseEntity.status(HttpStatus.CREATED).body(repository.save(entry));
    }

    @DeleteMapping
    public ResponseEntity<Void> unregister(Authentication auth, @RequestParam String token) {
        if (auth == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        repository.findByOwnerEmailAndToken(auth.getName(), token).ifPresent(entry -> {
            entry.setActive(false);
            repository.save(entry);
        });
        return ResponseEntity.noContent().build();
    }
}
