package com.booksy.growth.controller;

import java.util.List;
import java.util.Map;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.booksy.growth.service.LoyaltyCardService;
import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.PublicIdKind;

/** Stamp cards, from the salon's side. Under /api/businesses so the tenant filter applies. */
@RestController
@RequestMapping("/api/businesses/{businessId}/loyalty-cards")
@RequiredArgsConstructor
public class LoyaltyCardController {

    /** Admin switches (feature_flags): switched off = 403 FEATURE_DISABLED; the clients hide the feature. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.booksy.platform.features.FeatureGate features;

    private void requireFeature(String key, Long businessId) {
        if (features != null) features.require(key, businessId);
    }


    private final LoyaltyCardService cards;
    private final com.booksy.platform.ids.api.PublicIds publicIds;

    @GrowthIdsOut.Out(PublicIdKind.LOYALTY_CARD)
    @GetMapping
    public List<Map<String, Object>> list(@PathVariable long businessId) {
        requireFeature("loyalty_cards", businessId);
        return cards.list(businessId);
    }

    @GrowthIdsOut.Out(PublicIdKind.LOYALTY_CARD)
    @PostMapping
    public ResponseEntity<Map<String, Object>> create(@PathVariable long businessId,
                                                      @RequestBody Map<String, Object> body) {
        requireFeature("loyalty_cards", businessId);
        return ResponseEntity.status(HttpStatus.CREATED).body(cards.create(businessId,
                GrowthIdsOut.in(publicIds, body, Map.of("rewardServiceId", PublicIdKind.SERVICE), businessId)));
    }

    @DeleteMapping("/{cardId}")
    public ResponseEntity<Void> deactivate(@PathVariable long businessId, @PathVariable @IdOf(PublicIdKind.LOYALTY_CARD) long cardId) {
        requireFeature("loyalty_cards", businessId);
        cards.deactivate(businessId, cardId);
        return ResponseEntity.noContent().build();
    }

    @GrowthIdsOut.Out(PublicIdKind.LOYALTY_CARD)
    @PutMapping("/{cardId}/style")
    public Map<String, Object> restyle(@PathVariable long businessId, @PathVariable @IdOf(PublicIdKind.LOYALTY_CARD) long cardId,
                                       @RequestBody Map<String, Object> body) {
        requireFeature("loyalty_cards", businessId);
        return cards.restyle(businessId, cardId,
                GrowthIdsOut.in(publicIds, body, Map.of("rewardServiceId", PublicIdKind.SERVICE), businessId));
    }

    @GrowthIdsOut.Out(PublicIdKind.CLIENT_LOYALTY_CARD)
    @GetMapping("/{cardId}/holders")
    public List<Map<String, Object>> holders(@PathVariable long businessId, @PathVariable @IdOf(PublicIdKind.LOYALTY_CARD) long cardId) {
        requireFeature("loyalty_cards", businessId);
        return cards.holders(businessId, cardId);
    }

    @PostMapping("/{cardId}/holders/{clientId}")
    public Map<String, Object> addHolder(@PathVariable long businessId, @PathVariable @IdOf(PublicIdKind.LOYALTY_CARD) long cardId,
                                         @PathVariable @IdOf(PublicIdKind.CLIENT) long clientId) {
        requireFeature("loyalty_cards", businessId);
        cards.addHolder(businessId, cardId, clientId);
        return Map.of("added", true);
    }

    @PostMapping("/{cardId}/holders/{clientId}/stamp")
    public Map<String, Object> stamp(@PathVariable long businessId, @PathVariable @IdOf(PublicIdKind.LOYALTY_CARD) long cardId,
                                     @PathVariable @IdOf(PublicIdKind.CLIENT) long clientId,
                                     @RequestBody(required = false) Map<String, Object> body) {
        requireFeature("loyalty_cards", businessId);
        int delta = body == null || body.get("delta") == null ? 1
                : Integer.parseInt(String.valueOf(body.get("delta")).trim());
        return cards.stamp(businessId, cardId, clientId, delta);
    }
}
