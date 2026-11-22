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

/** A customer's saved looks. Always the caller's own (the user comes from the token). */
@RestController
@RequestMapping("/api/customer")
public class CustomerLooksController {

    private final LooksService looks;
    private final JdbcTemplate jdbc;

    public CustomerLooksController(LooksService looks, JdbcTemplate jdbc) {
        this.looks = looks;
        this.jdbc = jdbc;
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

    private long userId(Authentication auth) {
        Long id = jdbc.query("SELECT id FROM users WHERE LOWER(email) = LOWER(?)",
                rs -> rs.next() ? rs.getLong(1) : null, auth == null ? "" : auth.getName());
        if (id == null) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        return id;
    }
}
