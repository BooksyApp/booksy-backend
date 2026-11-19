package com.booksy.integration.controller;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import com.booksy.integration.service.WebhookService;
import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.PublicIdKind;

/**
 * FG-W5-11: the owner's webhooks and their delivery log. Owner only (TeamPermissions).
 *
 * GET    /api/businesses/{businessId}/webhooks
 * POST   /api/businesses/{businessId}/webhooks                      the signing secret is in this answer only
 * PUT    /api/businesses/{businessId}/webhooks/{id}                 events, active
 * DELETE /api/businesses/{businessId}/webhooks/{id}
 * POST   /api/businesses/{businessId}/webhooks/{id}/test            queues a "ping"
 * GET    /api/businesses/{businessId}/webhooks/{id}/deliveries
 */
@RestController
@RequestMapping("/api/businesses/{businessId}/webhooks")
public class WebhookController {

    private final WebhookService webhooks;
    private final com.booksy.platform.settings.IntegrationSwitches switches;

    public WebhookController(WebhookService webhooks, com.booksy.platform.settings.IntegrationSwitches switches) {
        this.webhooks = webhooks;
        this.switches = switches;
    }

    public record CreateWebhookRequest(String url, List<String> events) {}

    public record UpdateWebhookRequest(List<String> events, Boolean active) {}

    @GetMapping
    public Map<String, Object> list(@PathVariable @IdOf(PublicIdKind.BUSINESS) long businessId) {
        return Map.of("webhooks", webhooks.list(businessId), "events", WebhookService.EVENTS);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Object> create(@PathVariable @IdOf(PublicIdKind.BUSINESS) long businessId,
            @RequestBody CreateWebhookRequest body) {
        if (!switches.enabled("webhooks")) {
            throw new org.springframework.web.server.ResponseStatusException(HttpStatus.FORBIDDEN,
                    "Webhooks are switched off by booqi for now");
        }
        return webhooks.create(businessId, body.url(), body.events());
    }

    @PutMapping("/{id}")
    public void update(@PathVariable @IdOf(PublicIdKind.BUSINESS) long businessId, @PathVariable UUID id,
            @RequestBody UpdateWebhookRequest body) {
        webhooks.update(businessId, id, body.events(), body.active());
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable @IdOf(PublicIdKind.BUSINESS) long businessId, @PathVariable UUID id) {
        webhooks.delete(businessId, id);
    }

    @PostMapping("/{id}/test")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public void test(@PathVariable @IdOf(PublicIdKind.BUSINESS) long businessId, @PathVariable UUID id) {
        webhooks.sendTest(businessId, id);
    }

    @GetMapping("/{id}/deliveries")
    public List<Map<String, Object>> deliveries(@PathVariable @IdOf(PublicIdKind.BUSINESS) long businessId,
            @PathVariable UUID id, @RequestParam(required = false, defaultValue = "50") int limit) {
        return webhooks.deliveries(businessId, id, limit);
    }
}
