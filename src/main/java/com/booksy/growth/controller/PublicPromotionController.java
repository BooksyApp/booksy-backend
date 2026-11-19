package com.booksy.growth.controller;

import java.util.List;
import java.util.Map;

import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.booksy.growth.service.PromotionEventService;
import com.booksy.growth.service.PromotionEventService.EventIn;

/**
 * The web telling us what a visitor actually saw and tapped (ADS-01).
 *
 * <p>Public, because browsing is anonymous; AppAudience lists it as web. Nothing here trusts the
 * client for identity or money: every event carries a token the server signed when it served the slot,
 * and who the viewer is comes from the verified sign-in or a first-party anonymous id.
 *
 * <p>Always 204: a counter that can fail a customer's page is worse than a lost event.
 */
@RestController
@RequestMapping("/api/public/promotions")
@RequiredArgsConstructor
public class PublicPromotionController {

    private static final com.fasterxml.jackson.databind.ObjectMapper JSON = new com.fasterxml.jackson.databind.ObjectMapper()
            .configure(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    private final PromotionEventService events;

    /** A batch of viewable impressions and clicks, sent with sendBeacon or a keepalive fetch. */
    @PostMapping(value = "/events", consumes = org.springframework.http.MediaType.ALL_VALUE)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void events(@RequestBody(required = false) String raw, HttpServletRequest req) {
        if (raw == null || raw.isBlank() || raw.length() > 64_000) return;
        try {
            EventsRequest body = JSON.readValue(raw, EventsRequest.class);
            if (body == null || body.events() == null) return;
            Authentication auth = SecurityContextHolder.getContext().getAuthentication();
            String email = auth != null && auth.isAuthenticated() && !"anonymousUser".equals(auth.getPrincipal())
                    ? String.valueOf(auth.getPrincipal()) : null;
            String role = auth == null ? null : auth.getAuthorities().stream().map(GrantedAuthority::getAuthority)
                    .filter(a -> a.startsWith("ROLE_")).map(a -> a.substring(5)).findFirst().orElse(null);
            String purpose = String.valueOf(req.getHeader("Sec-Purpose")) + String.valueOf(req.getHeader("Purpose"));
            boolean prefetch = purpose.toLowerCase().contains("prefetch") || purpose.toLowerCase().contains("prerender");
            events.ingest(body.events(), new PromotionEventService.Ctx(clientIp(req), req.getHeader("User-Agent"),
                    prefetch, Boolean.TRUE.equals(body.webdriver()), body.anonId(), email, role));
        } catch (Exception e) {
            org.slf4j.LoggerFactory.getLogger(PublicPromotionController.class)
                    .warn("promotion events failed: {}", e.toString());
        }
    }

    /**
     * Legacy: older apps tapped here with only a salon id, which anybody could repeat. Counts nothing now;
     * it still answers 204 so those apps do not treat it as an error.
     */
    @PostMapping("/{businessId}/click")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void legacyClick(@PathVariable long businessId) {
        // intentionally empty
    }

    public record EventsRequest(String anonId, Boolean webdriver, List<EventIn> events) {}

    private static String clientIp(HttpServletRequest req) {
        String xff = req.getHeader("X-Forwarded-For");
        if (xff != null && !xff.isBlank()) return xff.split(",")[0].trim();
        return req.getRemoteAddr();
    }
}
