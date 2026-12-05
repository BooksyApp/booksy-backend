package com.booksy.growth.funnel;

import java.nio.charset.StandardCharsets;

import jakarta.servlet.http.HttpServletRequest;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Anonymous funnel events from the salon apps and the landing page. Always 204, whatever was sent,
 * so a tracking call can never surface as an error in the client. Accepts any content type so the
 * web can use navigator.sendBeacon.
 */
@RestController
@RequestMapping("/api/public/funnel")
@Slf4j
public class PublicFunnelController {

    private static final ObjectMapper JSON = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    private final FunnelEventService events;
    private final boolean trustForwardedFor;

    public PublicFunnelController(FunnelEventService events,
            @Value("${rate-limit.trust-forwarded-for:true}") boolean trustForwardedFor) {
        this.events = events;
        this.trustForwardedFor = trustForwardedFor;
    }

    @PostMapping(value = "/events", consumes = MediaType.ALL_VALUE)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void event(@RequestBody(required = false) String raw, HttpServletRequest req) {
        if (raw == null || raw.isBlank() || raw.getBytes(StandardCharsets.UTF_8).length > FunnelEventService.MAX_BODY_BYTES) {
            return;
        }
        try {
            events.ingest(JSON.readValue(raw, FunnelEventService.EventIn.class), clientIp(req), req.getHeader("User-Agent"));
        } catch (Exception e) {
            log.debug("funnel event dropped: {}", e.getClass().getSimpleName());
        }
    }

    private String clientIp(HttpServletRequest r) {
        String xff = trustForwardedFor ? r.getHeader("X-Forwarded-For") : null;
        if (xff != null && !xff.isBlank()) {
            int c = xff.indexOf(',');
            return (c > 0 ? xff.substring(0, c) : xff).trim();
        }
        return r.getRemoteAddr();
    }
}
