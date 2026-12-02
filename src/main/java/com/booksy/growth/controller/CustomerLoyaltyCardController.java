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

    /** Admin switches (feature_flags): switched off = 403 FEATURE_DISABLED; the clients hide the feature. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.booksy.platform.features.FeatureGate features;

    private void requireFeature(String key, Long businessId) {
        if (features != null) features.require(key, businessId);
    }


    private final LoyaltyCardService cards;

    @GetMapping("/api/customer/loyalty-cards")
    public List<Map<String, Object>> mine(Authentication auth) {
        if (com.booksy.platform.features.FeatureGate.off(features, "loyalty_cards", null)) return List.of();
        if (auth == null || auth.getName() == null || auth.getName().isBlank()) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Authentication required");
        }
        return cards.forCustomer(auth.getName());
    }
}
