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
import com.booksy.notification.service.WebPushService;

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
    private final WebPushService webPush;

    /** The VAPID public key a browser needs to subscribe. Signed-in customers/staff only. */
    @GetMapping("/web-push-key")
    public java.util.Map<String, String> webPushKey() {
        return java.util.Map.of("publicKey", webPush.publicKey());
    }

    @PostMapping
    public ResponseEntity<DeviceToken> register(Authentication auth, @Valid @RequestBody DeviceTokenRequest req,
                                                @RequestHeader(value = "X-User-App", required = false) String tokenApp) {
        if (auth == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        // A browser subscription is JSON that names the push service to call: only real ones are kept.
        if ("WEB".equals(req.platform()) && !WebPushService.validSubscription(req.token())) {
            return ResponseEntity.status(HttpStatus.BAD_REQUEST).build();
        }
        DeviceToken entry = repository.findByOwnerEmailAndToken(auth.getName(), req.token())
                .orElseGet(DeviceToken::new);
        entry.setOwnerEmail(auth.getName());
        entry.setToken(req.token());
        entry.setPlatform(req.platform());
        entry.setApp(appOf(req.app(), tokenApp));
        entry.setActive(true);
        entry.setLastSeenAt(LocalDateTime.now());
        return ResponseEntity.status(HttpStatus.CREATED).body(repository.save(entry));
    }

    /**
     * Which app owns this device. The client's own marker wins; without one the signed-in context decides (a customer
     * session = the customer app, a salon-panel session = the Business app), so one account that is both a customer and
     * salon staff never has its customer phone treated as a salon device. No marker and no context: the Business app,
     * as before.
     */
    public static String appOf(String sent, String tokenApp) {
        if (sent != null && !sent.isBlank()) return sent;
        return "web".equals(tokenApp) ? "CUSTOMER" : "BUSINESS";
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
