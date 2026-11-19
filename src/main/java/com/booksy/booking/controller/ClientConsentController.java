package com.booksy.booking.controller;

import java.util.List;
import java.util.Map;

import org.springframework.web.bind.annotation.*;

import com.booksy.booking.service.ConsentFormService;
import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.PublicIdKind;

/**
 * FG-W4-02: the signed forms on a client's card. Sensitive answers are hidden unless the caller is
 * the owner, a manager, or the staff member who did the visit.
 *
 * GET /api/clients/{clientId}/consent-submissions
 */
@RestController
@RequestMapping("/api/clients")
public class ClientConsentController {

    private final ConsentFormService forms;

    public ClientConsentController(ConsentFormService forms) {
        this.forms = forms;
    }

    @GetMapping("/{clientId}/consent-submissions")
    public List<Map<String, Object>> submissions(@PathVariable @IdOf(PublicIdKind.CLIENT) long clientId,
                                                 @RequestHeader(value = "X-User-Id", required = false) String userIdHeader) {
        return forms.clientSubmissions(clientId, parseUserId(userIdHeader));
    }

    private static Long parseUserId(String header) {
        if (header == null || header.isBlank()) return null;
        try {
            return Long.parseLong(header.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
