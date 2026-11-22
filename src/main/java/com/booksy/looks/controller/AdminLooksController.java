package com.booksy.looks.controller;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.booksy.looks.service.LooksService;

/** Platform admins decide which looks go public. */
@RestController
@RequestMapping("/api/admin/looks")
@PreAuthorize("hasRole('ADMIN')")
public class AdminLooksController {

    private final LooksService looks;

    public AdminLooksController(LooksService looks) {
        this.looks = looks;
    }

    @GetMapping
    public List<Map<String, Object>> list(@RequestParam(required = false) String status) {
        return looks.adminList(status);
    }

    @PostMapping("/{id}/approve")
    public Map<String, Object> approve(@PathVariable UUID id, Authentication auth) {
        return looks.review(id, true, null, auth == null ? "unknown" : auth.getName());
    }

    public record Reject(String note) {}

    @PostMapping("/{id}/reject")
    public Map<String, Object> reject(@PathVariable UUID id, @RequestBody(required = false) Reject body, Authentication auth) {
        return looks.review(id, false, body == null ? null : body.note(), auth == null ? "unknown" : auth.getName());
    }

    /** Take a published look down (post-moderation). */
    @PostMapping("/{id}/hide")
    public Map<String, Object> hide(@PathVariable UUID id, @RequestBody(required = false) Reject body, Authentication auth) {
        return looks.hide(id, body == null ? null : body.note(), auth == null ? "unknown" : auth.getName());
    }

    /** Reports reviewed, the look stays. */
    @PostMapping("/{id}/dismiss-reports")
    @org.springframework.web.bind.annotation.ResponseStatus(org.springframework.http.HttpStatus.NO_CONTENT)
    public void dismiss(@PathVariable UUID id) {
        looks.resolveReports(id);
    }
}
