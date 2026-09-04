package com.booksy.growth.controller;

import java.util.Map;

import jakarta.validation.Valid;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import com.booksy.growth.dto.IssueGiftCardRequest;
import com.booksy.growth.dto.RedeemGiftCardRequest;
import com.booksy.growth.service.GiftCardService;

/**
 * #301: gift cards.
 *
 *   POST /api/gift-cards                 issue a card (owner; businessId in the body)
 *   GET  /api/gift-cards/{code}          look a card up
 *   POST /api/gift-cards/{code}/redeem   spend {amount} off it
 */
@RestController
@RequestMapping("/api/gift-cards")
public class GiftCardController {

    private final GiftCardService giftCards;

    public GiftCardController(GiftCardService giftCards) {
        this.giftCards = giftCards;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Object> issue(@Valid @RequestBody IssueGiftCardRequest body) {
        return giftCards.issue(body.businessId(), body.amount(), body.email(), body.expiresAt());
    }

    @GetMapping("/{code}")
    public Map<String, Object> lookup(@PathVariable String code) {
        return giftCards.lookup(code);
    }

    @PostMapping("/{code}/redeem")
    public Map<String, Object> redeem(@PathVariable String code, @Valid @RequestBody RedeemGiftCardRequest body) {
        return giftCards.redeem(code, body.amount());
    }
}
