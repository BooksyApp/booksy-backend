package com.booksy.growth.assisted;

import java.util.Map;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/**
 * The set-password page's first call: whose salon is this link for. The password itself is set through the
 * existing {@code POST /api/public/auth/password/reset}; this path sits under /api/public/auth/ so it gets the strict
 * rate-limit bucket.
 */
@RestController
public class AssistedClaimController {

    private final AssistedSalonService service;

    public AssistedClaimController(AssistedSalonService service) {
        this.service = service;
    }

    @GetMapping("/api/public/auth/assisted-claim/{token}")
    public Map<String, Object> preview(@PathVariable String token) {
        return service.preview(token);
    }
}
