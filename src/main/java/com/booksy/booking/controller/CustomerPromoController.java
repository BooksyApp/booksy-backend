package com.booksy.booking.controller;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.growth.api.PromoApi;

/**
 * customer-app: check a promo code before booking with it.
 *
 * Promo codes were creatable in the manager app (#28) and priceable through
 * {@link PromoApi}, but no customer-reachable route existed — /api/promo-codes is the
 * salon's own surface. A customer could not find out whether a code they were given
 * works until the salon rang it up, by which point they had made the trip.
 *
 * Returns the discount rather than a bare yes/no, so the booking summary can show what
 * the code is actually worth on this basket.
 */
@RestController
@RequestMapping("/api/customer/promo")
@RequiredArgsConstructor
public class CustomerPromoController {

    private final PromoApi promoApi;

    @GetMapping("/validate")
    public Map<String, Object> validate(
            Authentication auth,
            @RequestParam long businessId,
            @RequestParam String code,
            @RequestParam(required = false) BigDecimal subtotal) {
        if (auth == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Authentication required");
        }
        BigDecimal base = subtotal == null ? BigDecimal.ZERO : subtotal;
        // discountFor throws a 4xx naming the reason (unknown / expired / fully used),
        // which is what the customer needs to read — so it is deliberately not caught.
        BigDecimal discount = promoApi.discountFor(businessId, code, base);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("code", code.trim().toUpperCase());
        out.put("valid", true);
        out.put("discount", discount);
        out.put("subtotal", base);
        out.put("total", base.subtract(discount).max(BigDecimal.ZERO));
        return out;
    }
}
