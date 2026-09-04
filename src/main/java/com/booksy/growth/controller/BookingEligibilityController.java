package com.booksy.growth.controller;

import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.growth.service.NoShowGuardService;

/**
 * #307: the customer app checks this before showing the booking form.
 *   GET /api/customer/booking-eligibility/{businessId}
 *       -> {businessId, noShowCount, threshold, windowDays, blocked}
 */
@RestController
@RequestMapping("/api/customer/booking-eligibility")
public class BookingEligibilityController {

    private final NoShowGuardService noShow;

    public BookingEligibilityController(NoShowGuardService noShow) {
        this.noShow = noShow;
    }

    @GetMapping("/{businessId}")
    public Map<String, Object> check(Authentication auth, @PathVariable long businessId) {
        if (auth == null || auth.getName() == null || auth.getName().isBlank()) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Authentication required");
        }
        return noShow.eligibility(businessId, auth.getName());
    }
}
