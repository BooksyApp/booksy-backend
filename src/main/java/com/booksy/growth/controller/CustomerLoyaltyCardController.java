package com.booksy.growth.controller;

import java.util.List;
import java.util.Map;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.growth.service.LoyaltyCardService;

/**
 * The customer's stamp cards.
 *
 * The salon could run a card and the customer had no way to see one — so the whole point
 * of a stamp card, watching it fill, did not exist on the side that fills it.
 */
@RestController
@RequiredArgsConstructor
public class CustomerLoyaltyCardController {

    private final LoyaltyCardService cards;

    @GetMapping("/api/customer/loyalty-cards")
    public List<Map<String, Object>> mine(Authentication auth) {
        if (auth == null || auth.getName() == null || auth.getName().isBlank()) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Authentication required");
        }
        return cards.forCustomer(auth.getName());
    }
}
