package com.booksy.growth.controller;

import java.util.List;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.growth.service.FavoritesService;

/**
 * #304: a customer's favourite businesses. Under /api/customer/** (authenticated
 * CUSTOMER JWT, tenant-exempt), keyed by the caller's own email.
 *
 *   GET    /api/customer/favorites
 *   PUT    /api/customer/favorites/{businessId}
 *   DELETE /api/customer/favorites/{businessId}
 */
@RestController
@RequestMapping("/api/customer/favorites")
public class FavoritesController {

    private final FavoritesService favorites;

    public FavoritesController(FavoritesService favorites) {
        this.favorites = favorites;
    }

    private static String email(Authentication auth) {
        if (auth == null || auth.getName() == null || auth.getName().isBlank()) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Authentication required");
        }
        return auth.getName();
    }

    @GetMapping
    public List<Map<String, Object>> list(Authentication auth) {
        return favorites.list(email(auth));
    }

    @PutMapping("/{businessId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void add(Authentication auth, @PathVariable long businessId) {
        favorites.add(email(auth), businessId);
    }

    @DeleteMapping("/{businessId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void remove(Authentication auth, @PathVariable long businessId) {
        favorites.remove(email(auth), businessId);
    }
}
