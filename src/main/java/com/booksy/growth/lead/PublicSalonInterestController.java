package com.booksy.growth.lead;

import java.util.Map;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.booksy.platform.web.CurrentClientPlatform;

/** Anonymous interest form for the first-20 invite. Throttled by RateLimitFilter (AUTH tier) and per IP/hour. */
@RestController
@RequestMapping("/api/public/salon-interest")
@RequiredArgsConstructor
public class PublicSalonInterestController {

    private final SalonLeadService service;

    @PostMapping
    @ResponseStatus(HttpStatus.ACCEPTED)
    public Map<String, String> submit(@Valid @RequestBody SalonInterestRequest body, HttpServletRequest http) {
        service.submit(body, clientIp(http), CurrentClientPlatform.current().name());
        return Map.of("status", "RECEIVED");
    }

    private static String clientIp(HttpServletRequest r) {
        String xff = r.getHeader("X-Forwarded-For");
        if (xff != null && !xff.isBlank()) {
            int c = xff.indexOf(',');
            return (c > 0 ? xff.substring(0, c) : xff).trim();
        }
        return r.getRemoteAddr() == null ? "unknown" : r.getRemoteAddr();
    }
}
