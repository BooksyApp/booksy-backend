package com.booksy.integration.controller;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import com.booksy.integration.service.ApiKeyService;
import com.booksy.integration.service.ApiScopes;
import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.PublicIdKind;

/**
 * FG-W5-11: the owner's API keys (hub, Settings > Integrations). Owner only (TeamPermissions).
 *
 * GET    /api/businesses/{businessId}/api-keys
 * POST   /api/businesses/{businessId}/api-keys     the secret is in this answer only
 * DELETE /api/businesses/{businessId}/api-keys/{keyId}   revoke
 */
@RestController
@RequestMapping("/api/businesses/{businessId}/api-keys")
public class ApiKeyController {

    private final ApiKeyService keys;

    public ApiKeyController(ApiKeyService keys) {
        this.keys = keys;
    }

    public record CreateKeyRequest(String name, List<String> scopes) {}

    @GetMapping
    public Map<String, Object> list(@PathVariable @IdOf(PublicIdKind.BUSINESS) long businessId) {
        return Map.of("keys", keys.list(businessId), "scopes", ApiScopes.ALL);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Object> create(@PathVariable @IdOf(PublicIdKind.BUSINESS) long businessId,
            @RequestBody CreateKeyRequest body, HttpServletRequest request) {
        String user = request.getHeader("X-User-Id");
        Long userId = null;
        try {
            if (user != null && !user.isBlank()) userId = Long.parseLong(user.trim());
        } catch (NumberFormatException ignored) { /* stays null */ }
        return keys.create(businessId, body.name(), body.scopes(), userId);
    }

    @DeleteMapping("/{keyId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void revoke(@PathVariable @IdOf(PublicIdKind.BUSINESS) long businessId, @PathVariable UUID keyId) {
        keys.revoke(businessId, keyId);
    }
}
