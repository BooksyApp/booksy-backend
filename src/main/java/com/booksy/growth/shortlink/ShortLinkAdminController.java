package com.booksy.growth.shortlink;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;

import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** Short links and their numbers, for the back office. FULL admins only (see AdminAccess); every write is audited. */
@RestController
@RequestMapping("/api/admin/short-links")
@PreAuthorize("hasRole('ADMIN')")
public class ShortLinkAdminController {

    private final ShortLinkService service;

    public ShortLinkAdminController(ShortLinkService service) {
        this.service = service;
    }

    public record ActiveRequest(Boolean active) {}

    @GetMapping
    public List<Map<String, Object>> list() {
        return service.list();
    }

    @ResponseStatus(HttpStatus.CREATED)
    @PostMapping
    public Map<String, Object> create(Authentication auth, @RequestBody ShortLinkService.CreateRequest body) {
        try {
            return service.create(body, actor(auth));
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        }
    }

    @PatchMapping("/{code}")
    public Map<String, Object> patch(Authentication auth, @PathVariable String code, @RequestBody ActiveRequest body) {
        if (body.active() == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "active tələb olunur");
        try {
            return service.setActive(code, body.active(), actor(auth));
        } catch (NoSuchElementException e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, e.getMessage());
        }
    }

    @GetMapping("/{code}/stats")
    public Map<String, Object> stats(@PathVariable String code,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        try {
            return service.stats(code, from, to);
        } catch (NoSuchElementException e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, e.getMessage());
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        }
    }

    private static String actor(Authentication auth) {
        return auth == null || auth.getName() == null ? "unknown" : auth.getName();
    }
}
