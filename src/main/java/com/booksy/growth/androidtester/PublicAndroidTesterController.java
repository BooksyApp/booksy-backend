package com.booksy.growth.androidtester;

import java.nio.charset.StandardCharsets;

import jakarta.servlet.http.HttpServletRequest;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Anonymous "let me test the Android app" form. Always 204, so the endpoint cannot be used to find out who has asked. */
@RestController
@RequestMapping("/api/public/android-tester")
public class PublicAndroidTesterController {

    private static final int MAX_BODY_BYTES = 2048;
    private static final ObjectMapper JSON = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    private final AndroidTesterService service;
    private final boolean trustForwardedFor;

    public PublicAndroidTesterController(AndroidTesterService service,
            @Value("${rate-limit.trust-forwarded-for:true}") boolean trustForwardedFor) {
        this.service = service;
        this.trustForwardedFor = trustForwardedFor;
    }

    @PostMapping(consumes = MediaType.ALL_VALUE)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void request(@RequestBody(required = false) String raw, HttpServletRequest req) {
        if (raw == null || raw.isBlank() || raw.getBytes(StandardCharsets.UTF_8).length > MAX_BODY_BYTES) return;
        try {
            service.request(JSON.readValue(raw, AndroidTesterService.RequestIn.class), clientIp(req));
        } catch (Exception ignored) {
            // 204 whatever was sent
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
