package com.booksy.moderation.controller;

import java.util.List;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.booksy.moderation.service.ModerationService;

/** The back office's queue of customer content reports (looks, stories, reviews, chats, salons). */
@RestController
@RequestMapping("/api/admin/content-reports")
@PreAuthorize("hasRole('ADMIN')")
public class AdminContentReportsController {

    private final ModerationService moderation;

    public AdminContentReportsController(ModerationService moderation) {
        this.moderation = moderation;
    }

    /** status OPEN (default) | CLOSED | ALL, newest first. */
    @GetMapping
    public List<Map<String, Object>> list(@RequestParam(required = false) String status,
            @RequestParam(defaultValue = "200") int limit) {
        return moderation.adminReports(status, limit);
    }

    @GetMapping("/open-count")
    public Map<String, Long> openCount() {
        return Map.of("open", moderation.openReports());
    }

    public record Resolve(String resolution) {}

    @PostMapping("/{id}/close")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void close(@PathVariable String id, @RequestBody(required = false) Resolve body, Authentication auth) {
        moderation.close(id, auth == null ? "admin" : auth.getName(), body == null ? null : body.resolution());
    }
}
