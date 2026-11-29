package com.booksy.looks.controller;

import java.util.Map;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.looks.service.LooksService;
import com.booksy.moderation.api.CustomerBlocksApi;

/** A customer's saved looks. Always the caller's own (the user comes from the token). */
@RestController
@RequestMapping("/api/customer")
public class CustomerLooksController {

    private final LooksService looks;
    private final JdbcTemplate jdbc;
    private final CustomerBlocksApi blocks;

    public CustomerLooksController(LooksService looks, JdbcTemplate jdbc, CustomerBlocksApi blocks) {
        this.looks = looks;
        this.jdbc = jdbc;
        this.blocks = blocks;
    }

    @GetMapping("/saved-looks")
    public Map<String, Object> saved(Authentication auth, @RequestParam(required = false) Integer limit,
            @RequestParam(required = false) String cursor) {
        return looks.saved(userId(auth), limit, cursor);
    }

    @PostMapping("/looks/{id}/save")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void save(Authentication auth, @PathVariable UUID id) {
        looks.save(userId(auth), id);
    }

    @DeleteMapping("/looks/{id}/save")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void unsave(Authentication auth, @PathVariable UUID id) {
        looks.unsave(userId(auth), id);
    }

    @PostMapping("/looks/{id}/like")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void like(Authentication auth, @PathVariable UUID id) {
        looks.like(userId(auth), id);
    }

    @DeleteMapping("/looks/{id}/like")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void unlike(Authentication auth, @PathVariable UUID id) {
        looks.unlike(userId(auth), id);
    }

    public record Report(String reason) {}

    @PostMapping("/looks/{id}/report")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void report(Authentication auth, @PathVariable UUID id, @org.springframework.web.bind.annotation.RequestBody(required = false) Report body) {
        looks.report(userId(auth), id, body == null ? null : body.reason());
    }

    /** The stories rail with the caller's seen state. */
    @GetMapping("/stories")
    public java.util.List<Map<String, Object>> stories(Authentication auth, @RequestParam(required = false) Integer limit) {
        long uid = userId(auth);
        return looks.storiesFor(uid, limit, blocks.forUser(uid).salons());
    }

    @PostMapping("/stories/{salonId}/seen")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void storySeen(Authentication auth, @PathVariable UUID salonId) {
        looks.markStoriesSeen(userId(auth), salonId);
    }

    private long userId(Authentication auth) {
        Long id = jdbc.query("SELECT id FROM users WHERE LOWER(email) = LOWER(?)",
                rs -> rs.next() ? rs.getLong(1) : null, auth == null ? "" : auth.getName());
        if (id == null) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        return id;
    }
}
