package com.booksy.growth.controller;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.booksy.growth.service.PromotionService;

/**
 * The apps telling us a promoted salon was opened (#143).
 *
 * <p>Public and unauthenticated, because browsing is: a customer who has not signed in
 * still sees promoted salons and still taps them, and a click rate that counted only
 * signed-in taps would understate what the salon paid for.
 *
 * <p>Impressions are not reported this way — the server counts those itself, where it
 * knows what it actually returned. A client that could inflate its own impressions is a
 * client that can invoice the salon for views nobody had.
 */
@RestController
@RequestMapping("/api/public/promotions")
@RequiredArgsConstructor
public class PublicPromotionController {

    private final PromotionService promotions;

    /**
     * A promoted salon was opened.
     *
     * <p>204 whatever happens. The tap has already worked as far as the customer is
     * concerned — they are looking at the salon — and a counter that can fail their
     * navigation is worse than a lost click.
     */
    @PostMapping("/{businessId}/click")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void click(@PathVariable long businessId, @RequestBody(required = false) ClickRequest body) {
        promotions.record(java.util.List.of(businessId), body == null ? "list" : body.surface(), true);
    }

    /** Where it was tapped: "home", "list" or "search". */
    public record ClickRequest(String surface) {}
}
