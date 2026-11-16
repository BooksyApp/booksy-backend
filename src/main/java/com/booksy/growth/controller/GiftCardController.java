package com.booksy.growth.controller;

import java.util.Map;

import jakarta.validation.Valid;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import com.booksy.growth.dto.IssueGiftCardRequest;
import com.booksy.growth.dto.RedeemGiftCardRequest;
import com.booksy.growth.service.GiftCardService;
import com.booksy.platform.ids.api.PublicIdKind;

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
    private final com.booksy.platform.ids.api.PublicIds publicIds;

    public GiftCardController(GiftCardService giftCards, com.booksy.platform.ids.api.PublicIds publicIds) {
        this.giftCards = giftCards;
        this.publicIds = publicIds;
    }

    @GrowthIdsOut.Out(PublicIdKind.GIFT_CARD)
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Object> issue(@Valid @RequestBody IssueGiftCardRequest body) {
        return giftCards.issue(GrowthIdsOut.in(publicIds, PublicIdKind.BUSINESS, body.businessId(), null), body.amount(), body.email(), body.expiresAt());
    }

    /**
     * SEC-08: a card is looked up and spent only by the salon that issued it. The
     * businessId is checked against the caller by TenantAuthorizationFilter and against
     * the card here; another salon's code answers 404 like a code that does not exist.
     */
    @GrowthIdsOut.Out(PublicIdKind.GIFT_CARD)
    @GetMapping("/{code}")
    public Map<String, Object> lookup(@PathVariable String code, @RequestParam long businessId) {
        return giftCards.lookupForBusiness(code, businessId);
    }

    @GrowthIdsOut.Out(PublicIdKind.GIFT_CARD)
    @PostMapping("/{code}/redeem")
    public Map<String, Object> redeem(@PathVariable String code, @RequestParam long businessId,
            @Valid @RequestBody RedeemGiftCardRequest body) {
        return giftCards.redeem(code, businessId, body.amount());
    }
}
